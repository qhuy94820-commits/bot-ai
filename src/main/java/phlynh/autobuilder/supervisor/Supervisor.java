package phlynh.autobuilder.supervisor;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.client.MinecraftClient;
import net.minecraft.util.math.BlockPos;
import phlynh.autobuilder.config.BuilderConfig;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

public final class Supervisor {
    public enum StallReason { NO_MATERIAL, NO_STAND, MOVE_TIMEOUT, OCCUPIED, REJECTED, NO_FACE, UNKNOWN }

    public enum Action {
        BUILD_TEMP_SCAFFOLD("build_temp_scaffold"),
        CLEAR_TEMP_SCAFFOLD("clear_temp_scaffold"),
        CLEAR_OBSTRUCTION("clear_obstruction"),
        DEFER_ZONE("defer_zone"),
        FORCE_RESTOCK("force_restock"),
        BREACH_AND_SEAL("breach_and_seal"),
        SKIP_BLOCK("skip_block");

        public final String id;

        Action(String id) {
            this.id = id;
        }

        static Action byId(String s) {
            for (Action a : values()) if (a.id.equals(s)) return a;
            return null;
        }
    }

    public record StallContext(StallReason reason, List<BlockPos> errors, String inventory, String surroundings, int unit) {}

    public record Decision(Action action, BlockPos pos, String source) {}

    private final RemoteAdvisor remote = new RemoteAdvisor();
    private final Map<String, Integer> repeats = new HashMap<>();
    private int lastProgress = -1;
    private int lastChangeTick;
    private boolean awaiting;

    /** Call every tick the builder is not in its building state so a stall is not counted across restocks. */
    public void touch(int tick) {
        lastChangeTick = tick;
    }

    /** True once per stall window when the progress counter has not moved. */
    public boolean stalled(int tick, int progress, int stallTicks) {
        if (progress != lastProgress) {
            lastProgress = progress;
            lastChangeTick = tick;
            repeats.clear();
            return false;
        }
        if (awaiting) return false;
        if (tick - lastChangeTick >= stallTicks) {
            lastChangeTick = tick;
            return true;
        }
        return false;
    }

    /** Delivers the decision on the client thread: immediately for the local rules, later for the remote advisor. */
    public void decide(StallContext ctx, BuilderConfig cfg, Consumer<Decision> apply) {
        Decision local = local(ctx, cfg.maxActionRepeat);
        if (!remote.enabled(cfg)) {
            record(local, ctx);
            apply.accept(local);
            return;
        }
        awaiting = true;
        remote.ask(cfg, prompt(ctx)).orTimeout(cfg.aiTimeoutSeconds, TimeUnit.SECONDS).whenComplete((text, err) ->
                MinecraftClient.getInstance().execute(() -> {
                    awaiting = false;
                    Decision d = local;
                    if (err == null && text != null && text.isPresent()) {
                        Decision r = parse(text.get(), ctx);
                        if (r != null && repeats.getOrDefault(key(r.action(), ctx, r.pos()), 0) < cfg.maxActionRepeat) d = r;
                    }
                    record(d, ctx);
                    apply.accept(d);
                }));
    }

    private static String key(Action a, StallContext ctx, BlockPos pos) {
        return a.id + "@" + (pos == null ? "-" : Long.toString(pos.asLong())) + "#" + ctx.unit();
    }

    private void record(Decision d, StallContext ctx) {
        repeats.merge(key(d.action(), ctx, d.pos()), 1, Integer::sum);
    }

    private static Action[] chain(StallReason r) {
        switch (r) {
            case NO_MATERIAL:
                return new Action[]{Action.FORCE_RESTOCK, Action.DEFER_ZONE, Action.SKIP_BLOCK};
            case NO_STAND:
            case MOVE_TIMEOUT:
                return new Action[]{Action.BUILD_TEMP_SCAFFOLD, Action.DEFER_ZONE, Action.SKIP_BLOCK};
            case OCCUPIED:
                return new Action[]{Action.CLEAR_OBSTRUCTION, Action.SKIP_BLOCK};
            case REJECTED:
                return new Action[]{Action.BREACH_AND_SEAL, Action.DEFER_ZONE, Action.SKIP_BLOCK};
            case NO_FACE:
            default:
                return new Action[]{Action.DEFER_ZONE, Action.SKIP_BLOCK};
        }
    }

    private Decision local(StallContext ctx, int max) {
        BlockPos pos = ctx.errors().isEmpty() ? null : ctx.errors().get(0);
        for (Action a : chain(ctx.reason())) {
            if (repeats.getOrDefault(key(a, ctx, pos), 0) < max) return new Decision(a, pos, "local");
        }
        return new Decision(Action.SKIP_BLOCK, pos, "local");
    }

    private static String prompt(StallContext ctx) {
        StringBuilder sb = new StringBuilder();
        sb.append("stall reason: ").append(ctx.reason()).append('\n');
        sb.append("failing blocks:\n");
        for (int i = 0; i < ctx.errors().size(); i++) {
            sb.append(i).append(": ").append(ctx.errors().get(i).toShortString()).append('\n');
        }
        sb.append("inventory: ").append(ctx.inventory()).append('\n');
        sb.append("surroundings: ").append(ctx.surroundings());
        return sb.toString();
    }

    private static Decision parse(String text, StallContext ctx) {
        try {
            int a = text.indexOf('{');
            int b = text.lastIndexOf('}');
            if (a < 0 || b <= a) return null;
            JsonObject o = JsonParser.parseString(text.substring(a, b + 1)).getAsJsonObject();
            Action act = Action.byId(o.get("action").getAsString());
            if (act == null) return null;
            int t = o.has("target") ? o.get("target").getAsInt() : -1;
            BlockPos pos = t >= 0 && t < ctx.errors().size() ? ctx.errors().get(t)
                    : (ctx.errors().isEmpty() ? null : ctx.errors().get(0));
            return new Decision(act, pos, "remote");
        } catch (RuntimeException e) {
            return null;
        }
    }
}
