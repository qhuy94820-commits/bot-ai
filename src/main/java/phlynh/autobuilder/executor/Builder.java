package phlynh.autobuilder.executor;

import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.FluidBlock;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.network.PlayerListEntry;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.registry.Registries;
import net.minecraft.text.Text;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Hand;
import net.minecraft.util.Identifier;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;
import phlynh.autobuilder.checkpoint.Checkpoint;
import phlynh.autobuilder.config.BuilderConfig;
import phlynh.autobuilder.logistics.Logistics;
import phlynh.autobuilder.placement.EasyPlaceCodec;
import phlynh.autobuilder.placement.PlacementSolver;
import phlynh.autobuilder.planner.BlockClassifier;
import phlynh.autobuilder.planner.Blueprint;
import phlynh.autobuilder.planner.Extras;
import phlynh.autobuilder.planner.LitematicReader;
import phlynh.autobuilder.planner.Planner;
import phlynh.autobuilder.supervisor.Supervisor;
import phlynh.autobuilder.supervisor.Supervisor.StallReason;

import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Base64;
import java.util.BitSet;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

public final class Builder {
    public enum State { IDLE, LOADING, INDEXING, BUILDING, RESTOCKING, EXTRAS, PAUSED, DONE }

    private record Verify(int idx, int due) {}

    private static Builder instance;

    public static synchronized Builder get() {
        if (instance == null) instance = new Builder();
        return instance;
    }

    private final MinecraftClient mc = MinecraftClient.getInstance();
    private BuilderConfig cfg = BuilderConfig.get();
    private Mover mover;
    private Logistics logistics;
    private final Breaker breaker = new Breaker();
    private final Supervisor supervisor = new Supervisor();
    private final ExtrasRunner extras = new ExtrasRunner();
    private EasyPlaceCodec codec;

    private State state = State.IDLE;
    private int tick;

    // session
    private Path schematic;
    private BlockPos origin;
    private BlockPos entrance;
    private Blueprint relative;
    private Extras relativeExtras = Extras.EMPTY;
    private int cloneDx, cloneDy, cloneDz, cloneCount = 1;
    private String sessionName;

    // plan state
    private Planner.Plan plan;
    private BitSet resolved = new BitSet();
    private BitSet awaiting = new BitSet();
    private final Map<Integer, String> skipped = new LinkedHashMap<>();
    private int done, skippedN;
    private int[] retryAt = new int[0];
    private byte[] attempts = new byte[0];
    private List<Extras.Task> extrasTasks = new ArrayList<>();
    private boolean extrasRan;

    // active unit
    private final ArrayDeque<Integer> queue = new ArrayDeque<>();
    private int activeNo = -1;
    private int[] au;
    private int cursor, nonDepLeft, depLeft, activeSweeps, depWaitStart = -1;

    // runtime
    private final ArrayList<Verify> verify = new ArrayList<>();
    private final ArrayDeque<BlockPos> breakQueue = new ArrayDeque<>();
    private final ArrayList<BlockPos> tempScaffold = new ArrayList<>();
    private final Set<Item> unavailable = new HashSet<>();
    private Map<Item, Integer> pendingRestock;
    private Set<Item> restockWanted = new HashSet<>();
    private int moveTarget = -1;
    private int breakApproaches;
    private boolean weSneak;
    private StallReason lastReason = StallReason.UNKNOWN;
    private final int[] errIdx = new int[3];
    private int errCount;

    private Builder() {}

    public void msg(String s) {
        if (mc.player != null) mc.player.sendMessage(Text.literal("[ab] " + s), false);
    }

    // ---------------------------------------------------------------- commands

    public String status() {
        if (plan == null) return "state=" + state + " (no plan loaded)";
        return String.format("state=%s total=%d done=%d skipped=%d unit=%s/%d queued=%d extras=%d/%d lastStall=%s",
                state, plan.bp.size(), done, skippedN, activeNo < 0 ? "-" : String.valueOf(activeNo + 1),
                plan.units.size(), queue.size(), extras.ok(), extras.total(), lastReason);
    }

    private boolean active() {
        return state == State.BUILDING || state == State.INDEXING || state == State.RESTOCKING
                || state == State.EXTRAS || state == State.LOADING;
    }

    public void load(Path file, BlockPos org, boolean fresh) {
        if (mc.player == null) return;
        if (state == State.PAUSED) stop();
        if (active()) {
            msg("stop or wait for the current job first");
            return;
        }
        schematic = file;
        origin = org.toImmutable();
        entrance = mc.player.getBlockPos();
        cloneDx = 0;
        cloneDy = 0;
        cloneDz = 0;
        cloneCount = 1;
        plan = null;
        state = State.LOADING;
        msg("loading " + file.getFileName() + " at " + origin.toShortString());
        Checkpoint.IO.execute(() -> {
            try {
                LitematicReader.Result r = LitematicReader.read(file);
                mc.execute(() -> {
                    relative = r.blueprint();
                    relativeExtras = r.extras();
                    msg(r.regions() + " region(s), " + relative.size() + " blocks, " + relative.palette.length + " palette states, "
                            + r.extras().tasks.size() + " extra task(s) (" + r.extras().ignoredEntities + " entities of other types ignored)");
                    if (!r.unknownBlocks().isEmpty()) {
                        msg("unknown block ids (left out): " + String.join(", ", r.unknownBlocks()));
                    }
                    replan(!fresh);
                });
            } catch (Throwable t) {
                mc.execute(() -> {
                    state = State.IDLE;
                    msg("load failed: " + t);
                });
            }
        });
    }

    public void cloneModule(int dx, int dy, int dz, int count) {
        if (relative == null) {
            msg("load a schematic first");
            return;
        }
        if (state == State.PAUSED) stop();
        if (active()) {
            msg("stop the current job first");
            return;
        }
        cloneDx = dx;
        cloneDy = dy;
        cloneDz = dz;
        cloneCount = count;
        msg("cloning " + count + "x with offset " + dx + " " + dy + " " + dz + " (progress of the earlier plan is not carried over)");
        replan(true);
    }

    private String sessionNameFor() {
        String n = schematic.getFileName().toString();
        int dot = n.lastIndexOf('.');
        if (dot > 0) n = n.substring(0, dot);
        String s = n + "_" + origin.getX() + "_" + origin.getY() + "_" + origin.getZ();
        if (cloneCount > 1) s += "_c" + cloneCount + "_" + cloneDx + "_" + cloneDy + "_" + cloneDz;
        return s;
    }

    private void replan(boolean useCheckpoint) {
        state = State.LOADING;
        sessionName = sessionNameFor();
        final Blueprint rel = relative;
        final BlockPos org = origin;
        final BlockPos ent = entrance;
        final BuilderConfig c = cfg;
        final int dx = cloneDx, dy = cloneDy, dz = cloneDz, cc = cloneCount;
        final String name = sessionName;
        Checkpoint.IO.execute(() -> {
            try {
                Blueprint src = cc > 1 ? rel.cloned(dx, dy, dz, cc) : rel;
                Blueprint bp = src.translated(org.getX(), org.getY(), org.getZ());
                Planner.Plan pl = Planner.plan(bp, c, ent);
                Checkpoint.State cp = useCheckpoint ? Checkpoint.load(name).orElse(null) : null;
                mc.execute(() -> activate(pl, cp));
            } catch (Throwable t) {
                mc.execute(() -> {
                    state = State.IDLE;
                    msg("plan failed: " + t);
                });
            }
        });
    }

    private List<Extras.Task> buildExtraTasks(Planner.Plan pl) {
        List<Extras.Task> out = new ArrayList<>();
        Extras ex = relativeExtras == null ? Extras.EMPTY : relativeExtras;
        if (cloneCount > 1) ex = ex.cloned(cloneDx, cloneDy, cloneDz, cloneCount);
        ex = ex.translated(origin.getX(), origin.getY(), origin.getZ());
        for (Extras.Task t : ex.tasks) {
            if (t.kind() == Extras.Kind.FILL && !cfg.fillContainerIds.contains(t.id())) continue;
            out.add(t);
        }
        for (int i = 0; i < pl.bp.size(); i++) {
            BlockState s = pl.bp.state(i);
            if (s.getBlock() instanceof FluidBlock && s.getFluidState().isStill()) {
                BlockPos b = pl.bp.blockPos(i);
                out.add(new Extras.Task(Extras.Kind.LIQUID, b.asLong(), b.getX() + 0.5, b.getY() + 0.5, b.getZ() + 0.5,
                        Registries.BLOCK.getId(s.getBlock()).getPath(), 0f, List.of()));
            }
        }
        out.sort(Comparator.comparingInt(t -> t.kind().ordinal()));
        return out;
    }

    private void activate(Planner.Plan pl, Checkpoint.State cp) {
        plan = pl;
        int n = pl.bp.size();
        resolved = new BitSet(n);
        awaiting = new BitSet(n);
        skipped.clear();
        done = 0;
        skippedN = 0;
        retryAt = new int[n];
        attempts = new byte[n];
        verify.clear();
        breakQueue.clear();
        tempScaffold.clear();
        unavailable.clear();
        au = null;
        activeNo = -1;
        moveTarget = -1;
        pendingRestock = null;
        extrasRan = false;
        extrasTasks = buildExtraTasks(pl);
        String note = "";
        if (cp != null && cp.total == n && cp.resolved != null) {
            try {
                resolved = BitSet.valueOf(Base64.getDecoder().decode(cp.resolved));
                for (Checkpoint.Skipped s : cp.skipped) {
                    if (s.index >= 0 && s.index < n) skipped.put(s.index, s.reason);
                }
                skippedN = skipped.size();
                done = Math.max(0, resolved.cardinality() - skippedN);
                note = ", checkpoint restored (" + done + " done, " + skippedN + " skipped)";
            } catch (IllegalArgumentException e) {
                resolved = new BitSet(n);
                skipped.clear();
                skippedN = 0;
                note = ", checkpoint unreadable, starting fresh";
            }
        } else if (cp != null) {
            note = ", checkpoint ignored (block count differs)";
        }
        refillQueue();
        int manual = 0;
        for (int i = 0; i < n; i++) {
            if (pl.kind(i) == BlockClassifier.Kind.MANUAL) manual++;
        }
        state = State.IDLE;
        msg("plan ready: " + n + " blocks in " + pl.units.size() + " units, " + manual
                + " handled by the extras pass or skipped (liquids, piston heads, no item), " + extrasTasks.size()
                + " extras task(s)" + note + ". /ab start to build");
    }

    private void refillQueue() {
        queue.clear();
        for (int u = 0; u < plan.units.size(); u++) {
            for (int i : plan.units.get(u).idx()) {
                if (!resolved.get(i)) {
                    queue.add(u);
                    break;
                }
            }
        }
    }

    private void ensureRuntime() {
        if (mover == null) {
            mover = new Mover(cfg);
            logistics = new Logistics(cfg, mover);
            logistics.setAvoid(this::pendingCell);
            if (!mover.enabled()) {
                msg("mover off (moverMode=" + cfg.moverMode + ", mod id '" + cfg.baritoneModId
                        + "'): building only inside reach of where you stand");
            }
        }
        codec = EasyPlaceCodec.forVersion(cfg.easyPlaceProtocolVersion);
        if (cfg.easyPlaceProtocolVersion != 0 && codec == null) {
            msg("easy place protocol v" + cfg.easyPlaceProtocolVersion + " has no codec in this build, using the vanilla placement solver");
        }
    }

    public void start() {
        if (plan == null || state == State.LOADING) {
            msg("no plan loaded");
            return;
        }
        if (active()) {
            msg("already running");
            return;
        }
        if (mc.player == null || mc.world == null) return;
        if (state == State.PAUSED) stop();
        ensureRuntime();
        refillQueue();
        pendingRestock = null;
        au = null;
        activeNo = -1;
        moveTarget = -1;
        extrasRan = false;
        verify.clear();
        awaiting.clear();
        lastReason = StallReason.UNKNOWN;
        errCount = 0;
        supervisor.touch(tick);
        if (mc.player.isCreative()) {
            state = State.BUILDING;
        } else {
            logistics.startIndex(mc.world, mc.player.getBlockPos());
            state = State.INDEXING;
        }
        msg("started: " + queue.size() + " units queued");
    }

    /** Runs only the extras pass (container fills, entities, liquids) on an already built plan. */
    public void runExtras() {
        if (plan == null || active()) {
            msg("load a plan and let the current job finish first");
            return;
        }
        if (mc.player == null) return;
        if (state == State.PAUSED) stop();
        ensureRuntime();
        if (extrasTasks.isEmpty()) {
            msg("no extras tasks in this plan");
            return;
        }
        extras.start(extrasTasks);
        extrasRan = true;
        state = State.EXTRAS;
        msg("extras: " + extrasTasks.size() + " task(s)");
    }

    public void pause() {
        if (state != State.BUILDING && state != State.INDEXING && state != State.RESTOCKING && state != State.EXTRAS) return;
        releaseInput();
        state = State.PAUSED;
        saveCheckpoint();
        msg("paused");
    }

    public void resume() {
        if (state != State.PAUSED) return;
        moveTarget = -1;
        pendingRestock = null;
        supervisor.touch(tick);
        state = State.BUILDING;
        msg("resumed (building; use /ab extras to re-run the extras pass)");
    }

    public void stop() {
        releaseInput();
        breakQueue.clear();
        verify.clear();
        if (awaiting != null) awaiting.clear();
        au = null;
        activeNo = -1;
        if (plan != null) saveCheckpoint();
        state = State.IDLE;
        msg("stopped");
    }

    public void save() {
        saveCheckpoint();
        msg("checkpoint saved");
    }

    public void materials() {
        if (plan == null) {
            msg("no plan loaded");
            return;
        }
        ensureRuntime();
        if (!logistics.hasIndex()) msg("no container index yet; /ab start indexes the chests around you");
        reportMaterials();
    }

    public void skippedReport() {
        if (plan == null) {
            msg("no plan loaded");
            return;
        }
        msg(skippedN + " skipped block(s)" + (skippedN > 15 ? ", first 15:" : ":"));
        int shown = 0;
        for (Map.Entry<Integer, String> e : skipped.entrySet()) {
            if (shown++ >= 15) break;
            msg(plan.bp.blockPos(e.getKey()).toShortString() + " " + e.getValue());
        }
    }

    public void setAi(boolean on) {
        cfg.aiEnabled = on;
        msg("remote supervisor " + (on ? "on" : "off") + " for this session (needs aiModel and the key env var; set aiEnabled in config.json to persist)");
    }

    public void reloadConfig() {
        if (active()) {
            msg("stop the current job before reloading the config");
            return;
        }
        cfg = BuilderConfig.reload();
        mover = null;
        logistics = null;
        msg("config reloaded");
    }

    public void onDisconnect() {
        if (state == State.BUILDING || state == State.INDEXING || state == State.RESTOCKING || state == State.EXTRAS) {
            releaseInput();
            state = State.PAUSED;
            saveCheckpoint();
        }
        weSneak = false;
    }

    // ---------------------------------------------------------------- tick

    public void tick() {
        tick++;
        if (state == State.IDLE || state == State.LOADING || state == State.DONE || state == State.PAUSED) return;
        ClientPlayerEntity p = mc.player;
        ClientWorld w = mc.world;
        if (p == null || w == null || mc.interactionManager == null) {
            onDisconnect();
            return;
        }
        if (!p.isAlive()) {
            pause();
            msg("paused: player is dead");
            return;
        }
        if (cfg.checkpointSeconds > 0 && tick % (cfg.checkpointSeconds * 20) == 0) saveCheckpoint();
        switch (state) {
            case BUILDING:
                processVerify(w);
                buildTick(p, w);
                if (state == State.BUILDING && supervisor.stalled(tick, done + skippedN, cfg.stallSeconds * 20)) fireSupervisor(p);
                break;
            case INDEXING:
                supervisor.touch(tick);
                setSneak(false);
                indexTick(p, w);
                break;
            case RESTOCKING:
                supervisor.touch(tick);
                setSneak(false);
                restockTick(p, w);
                break;
            case EXTRAS:
                supervisor.touch(tick);
                setSneak(false);
                if (extras.tick(mc, p, w, mover, cfg) == ExtrasRunner.Status.FINISHED) finishExtras();
                break;
            default:
                break;
        }
    }

    private boolean setSneak(boolean want) {
        if (want != weSneak) {
            mc.options.sneakKey.setPressed(want);
            weSneak = want;
        }
        return !want || (mc.player != null && mc.player.isSneaking());
    }

    private void releaseInput() {
        if (weSneak) {
            mc.options.sneakKey.setPressed(false);
            weSneak = false;
        }
        if (mover != null) mover.cancel(mc.player);
        breaker.cancel(mc);
    }

    private int verifyTicks(ClientPlayerEntity p) {
        int latency = 0;
        if (p.networkHandler != null) {
            PlayerListEntry e = p.networkHandler.getPlayerListEntry(p.getUuid());
            if (e != null) latency = e.getLatency();
        }
        return Math.max(cfg.verifyDelayTicks, latency / 50 + 2);
    }

    // ---------------------------------------------------------------- building

    private boolean pendingCell(long packed) {
        if (plan == null) return false;
        int k = plan.bp.indexAt(packed);
        return k >= 0 && !resolved.get(k);
    }

    private void noteErr(int i) {
        if (errCount >= errIdx.length) return;
        for (int j = 0; j < errCount; j++) {
            if (errIdx[j] == i) return;
        }
        errIdx[errCount++] = i;
    }

    private void bump(int i, int delay, String skipReason) {
        if (attempts[i] < 100) attempts[i]++;
        retryAt[i] = tick + delay;
        if (attempts[i] > cfg.maxRetries) skip(i, skipReason);
    }

    private void unitDec(int i) {
        if (plan.unitOf[i] != activeNo) return;
        if (plan.kind(i) == BlockClassifier.Kind.DEPENDENT) depLeft--;
        else nonDepLeft--;
    }

    private void unitInc(int i) {
        if (plan.unitOf[i] != activeNo) return;
        if (plan.kind(i) == BlockClassifier.Kind.DEPENDENT) depLeft++;
        else nonDepLeft++;
    }

    private void markResolved(int i) {
        if (resolved.get(i)) return;
        resolved.set(i);
        done++;
        unitDec(i);
        awaiting.clear(i);
    }

    private void markUnresolved(int i) {
        if (!resolved.get(i)) return;
        resolved.clear(i);
        if (skipped.remove(i) != null) skippedN--;
        else done--;
        awaiting.clear(i);
        unitInc(i);
    }

    private void skip(int i, String reason) {
        if (resolved.get(i)) return;
        resolved.set(i);
        skipped.put(i, reason);
        skippedN++;
        unitDec(i);
        awaiting.clear(i);
    }

    private void queueBreak(BlockPos pos) {
        if (breakQueue.size() < 64 && !breakQueue.contains(pos)) breakQueue.addLast(pos.toImmutable());
    }

    private boolean nextUnit() {
        while (!queue.isEmpty()) {
            int u = queue.poll();
            int[] idx = plan.units.get(u).idx();
            int nd = 0, dp = 0;
            for (int i : idx) {
                if (resolved.get(i)) continue;
                if (plan.kind(i) == BlockClassifier.Kind.DEPENDENT) dp++;
                else nd++;
            }
            if (nd + dp == 0) continue;
            activeNo = u;
            au = idx;
            cursor = 0;
            nonDepLeft = nd;
            depLeft = dp;
            activeSweeps = 0;
            depWaitStart = -1;
            return true;
        }
        return false;
    }

    private void deferActive() {
        if (au == null) return;
        queue.addLast(activeNo);
        au = null;
        activeNo = -1;
        moveTarget = -1;
        if (mover != null) mover.cancel(mc.player);
    }

    private void buildTick(ClientPlayerEntity p, ClientWorld w) {
        if (mover.goal() != null) {
            Mover.Status st = mover.tick(p);
            if (st == Mover.Status.TIMEOUT) {
                lastReason = StallReason.MOVE_TIMEOUT;
                if (moveTarget >= 0 && !resolved.get(moveTarget)) bump(moveTarget, 40, "unreachable");
                moveTarget = -1;
            } else if (st == Mover.Status.ARRIVED) {
                moveTarget = -1;
            }
        }
        if (mc.currentScreen != null) {
            setSneak(false);
            return;
        }
        if (!breakQueue.isEmpty() || breaker.busy()) {
            setSneak(false);
            stepBreaker(p, w);
            return;
        }
        if (au == null && !nextUnit()) {
            finishBuild();
            return;
        }
        while (cursor < au.length && resolved.get(au[cursor])) cursor++;
        if (nonDepLeft <= 0) {
            if (settleDependents(w)) unitDone(w);
            return;
        }

        boolean moving = mover.goal() != null;
        if (!setSneak(cfg.sneakWhilePlacing && !moving)) return;

        Vec3d eye = Geo.eye(p);
        double reach = p.getBlockInteractionRange() - cfg.reachMargin;
        boolean creative = p.isCreative();
        Set<String> ignored = cfg.ignored;
        int verifyTicks = verifyTicks(p);
        Set<Item> missing = new HashSet<>();
        StallReason reason = null;
        int placed = 0, scanned = 0, farIdx = -1;
        boolean aimed = false;
        errCount = 0;

        for (int k = cursor; k < au.length && scanned < cfg.scanWindow && placed < cfg.placePerTick; k++) {
            int i = au[k];
            if (resolved.get(i) || awaiting.get(i)) continue;
            scanned++;
            if (retryAt[i] > tick) continue;
            BlockPos tp = plan.bp.blockPos(i);
            BlockState want = plan.bp.state(i);
            int pal = plan.bp.pal[i];
            BlockClassifier.Kind kind = plan.kindByPal[pal];

            if (w.isOutOfHeightLimit(tp.getY())) {
                skip(i, "out_of_world");
                continue;
            }
            if (!w.getChunkManager().isChunkLoaded(tp.getX() >> 4, tp.getZ() >> 4)) continue;
            BlockState cur = w.getBlockState(tp);
            if (BlockClassifier.same(cur, want, ignored)) {
                markResolved(i);
                continue;
            }
            if (kind == BlockClassifier.Kind.MANUAL) {
                skip(i, "manual:" + BlockClassifier.path(want));
                continue;
            }
            if (kind == BlockClassifier.Kind.DEPENDENT) continue;
            if (!cur.isAir() && !cur.isReplaceable()) {
                if (reason == null) reason = StallReason.OCCUPIED;
                noteErr(i);
                if (cfg.fixWrongState) {
                    queueBreak(tp);
                    bump(i, 10, "occupied");
                } else {
                    retryAt[i] = tick + 40;
                }
                continue;
            }

            Item item = plan.itemByPal[pal];
            if (!creative && Stacks.count(p, item) == 0) {
                missing.add(item);
                if (reason == null) reason = StallReason.NO_MATERIAL;
                noteErr(i);
                continue;
            }
            if (!want.canPlaceAt(w, tp)) {
                if (reason == null) reason = StallReason.NO_FACE;
                noteErr(i);
                continue;
            }
            double lim = reach + 1.5;
            if (eye.squaredDistanceTo(Vec3d.ofCenter(tp)) > lim * lim) {
                if (farIdx < 0) farIdx = i;
                continue;
            }

            ItemStack stack = creative ? new ItemStack(item) : Stacks.stackOf(p, item);
            PlacementSolver.Job job = PlacementSolver.solve(w, p, tp, want, stack, ignored, eye, reach);
            if (job == null) {
                PlacementSolver.Job any = PlacementSolver.solve(w, p, tp, want, stack, ignored, null, 0);
                if (any == null) {
                    retryAt[i] = tick + 20;
                    if (reason == null) reason = StallReason.NO_FACE;
                    noteErr(i);
                } else if (farIdx < 0) {
                    farIdx = i;
                }
                continue;
            }

            if (cfg.requireLineOfSight) {
                BlockPos blocker = blockerOf(w, p, job);
                if (blocker != null) {
                    if (cfg.breachEnabled) breachBlocker(i, blocker);
                    if (reason == null) reason = StallReason.REJECTED;
                    noteErr(i);
                    retryAt[i] = tick + 10;
                    continue;
                }
            }

            if (job.needsRotation()) {
                if (placed == 0 && !aimed) {
                    if (attempts[i] >= cfg.maxRetries * 3) {
                        skip(i, "rotation_not_applied");
                        continue;
                    }
                    attempts[i]++;
                    p.setYaw(job.yaw());
                    p.setPitch(job.pitch());
                    aimed = true;
                }
                break;
            }

            if (!Stacks.equip(mc, p, item, cfg.builderHotbarSlot)) {
                missing.add(item);
                if (reason == null) reason = StallReason.NO_MATERIAL;
                noteErr(i);
                continue;
            }
            Vec3d hit = job.hit();
            if (codec != null) {
                Vec3d enc = codec.encode(want, tp, job.side(), hit);
                if (enc != null) hit = enc;
            }
            ActionResult r = mc.interactionManager.interactBlock(p, Hand.MAIN_HAND,
                    new BlockHitResult(hit, job.side(), job.support(), false));
            if (r.isAccepted()) {
                awaiting.set(i);
                verify.add(new Verify(i, tick + verifyTicks));
                placed++;
            } else {
                if (reason == null) reason = StallReason.REJECTED;
                noteErr(i);
                bump(i, 5, "placement_rejected");
            }
        }

        if (placed > 0) {
            lastReason = StallReason.UNKNOWN;
            return;
        }
        if (aimed) return;
        if (farIdx >= 0) {
            if (!moving) startMove(p, w, farIdx, reach);
            return;
        }
        if (reason != null) lastReason = reason;
        if (reason == StallReason.NO_MATERIAL && !missing.isEmpty() && !unavailable.containsAll(missing)) requestRestock(false);
    }

    private void startMove(ClientPlayerEntity p, ClientWorld w, int i, double reach) {
        BlockPos tp = plan.bp.blockPos(i);
        BlockState want = plan.bp.state(i);
        Item item = plan.itemByPal[plan.bp.pal[i]];
        ItemStack stack = p.isCreative() ? new ItemStack(item) : Stacks.stackOf(p, item);
        PlacementSolver.Job any = PlacementSolver.solve(w, p, tp, want, stack, cfg.ignored, null, 0);
        if (any == null) {
            bump(i, 20, "no_click_face");
            return;
        }
        if (!mover.enabled()) {
            lastReason = StallReason.NO_STAND;
            noteErr(i);
            bump(i, 60, "no_mover");
            return;
        }
        BlockPos stand = Mover.findStand(w, any.hit(), reach, cfg.standSearchRadius, this::pendingCell, Geo.pos(p), false);
        if (stand == null) {
            lastReason = StallReason.NO_STAND;
            noteErr(i);
            bump(i, 40, "no_stand");
            return;
        }
        moveTarget = i;
        mover.goTo(p, stand);
    }

    private void stepBreaker(ClientPlayerEntity p, ClientWorld w) {
        double reach = p.getBlockInteractionRange() - cfg.reachMargin;
        if (!breaker.busy()) {
            BlockPos next = breakQueue.peekFirst();
            if (next == null) return;
            if (w.getBlockState(next).isAir()) {
                breakQueue.pollFirst();
                breakApproaches = 0;
                return;
            }
            if (Geo.eye(p).squaredDistanceTo(Vec3d.ofCenter(next)) > reach * reach) {
                if (mover.goal() == null) {
                    BlockPos stand = mover.enabled()
                            ? Mover.findStand(w, Vec3d.ofCenter(next), reach, cfg.standSearchRadius, this::pendingCell, Geo.pos(p), false)
                            : null;
                    if (stand == null || ++breakApproaches > 3) {
                        breakQueue.pollFirst();
                        breakApproaches = 0;
                        msg("break target out of reach: " + next.toShortString());
                    } else {
                        mover.goTo(p, stand);
                    }
                }
                return;
            }
            breakQueue.pollFirst();
            breakApproaches = 0;
            breaker.start(next, cfg.autoTool, cfg.builderHotbarSlot);
            return;
        }
        if (breaker.tick(mc, reach) == Breaker.Result.FAILED) msg("break failed");
    }

    private void processVerify(ClientWorld w) {
        for (Iterator<Verify> it = verify.iterator(); it.hasNext(); ) {
            Verify v = it.next();
            if (v.due() > tick) continue;
            it.remove();
            int i = v.idx();
            awaiting.clear(i);
            if (resolved.get(i)) continue;
            BlockPos tp = plan.bp.blockPos(i);
            if (!w.getChunkManager().isChunkLoaded(tp.getX() >> 4, tp.getZ() >> 4)) continue;
            BlockState cur = w.getBlockState(tp);
            if (BlockClassifier.same(cur, plan.bp.state(i), cfg.ignored)) {
                markResolved(i);
            } else {
                lastReason = cur.isAir() ? StallReason.REJECTED : StallReason.OCCUPIED;
                bump(i, 3, cur.isAir() ? "server_rejected" : "wrong_state");
            }
        }
    }

    private boolean settleDependents(ClientWorld w) {
        if (depLeft <= 0) return true;
        for (int i : au) {
            if (resolved.get(i) || plan.kind(i) != BlockClassifier.Kind.DEPENDENT) continue;
            BlockPos tp = plan.bp.blockPos(i);
            if (!w.getChunkManager().isChunkLoaded(tp.getX() >> 4, tp.getZ() >> 4)) continue;
            if (BlockClassifier.same(w.getBlockState(tp), plan.bp.state(i), cfg.ignored)) markResolved(i);
        }
        if (depLeft <= 0) return true;
        if (depWaitStart < 0) depWaitStart = tick;
        if (tick - depWaitStart < 60) return false;
        for (int i : au) {
            if (!resolved.get(i) && plan.kind(i) == BlockClassifier.Kind.DEPENDENT) skip(i, "dependent_not_formed");
        }
        return true;
    }

    private void unitDone(ClientWorld w) {
        int reopened = 0;
        if (activeSweeps < 3) {
            for (int i : au) {
                if (!resolved.get(i) || skipped.containsKey(i)) continue;
                BlockPos tp = plan.bp.blockPos(i);
                if (!w.getChunkManager().isChunkLoaded(tp.getX() >> 4, tp.getZ() >> 4)) continue;
                if (!BlockClassifier.same(w.getBlockState(tp), plan.bp.state(i), cfg.ignored)) {
                    markUnresolved(i);
                    retryAt[i] = tick + 5;
                    reopened++;
                }
            }
        }
        if (reopened > 0) {
            activeSweeps++;
            cursor = 0;
            depWaitStart = -1;
            msg("sweep reopened " + reopened + " block(s)");
            return;
        }
        clearScaffold();
        if (plan.units.size() <= 40 || activeNo % 10 == 0) {
            msg(String.format("unit %d/%d finished (%d done, %d skipped overall)", activeNo + 1, plan.units.size(), done, skippedN));
        }
        au = null;
        activeNo = -1;
        saveCheckpoint();
    }

    private void finishBuild() {
        if (!tempScaffold.isEmpty()) {
            clearScaffold();
            return;
        }
        releaseInput();
        saveCheckpoint();
        if (cfg.runExtras && !extrasTasks.isEmpty() && !extrasRan) {
            extrasRan = true;
            extras.start(extrasTasks);
            state = State.EXTRAS;
            msg(String.format("blocks finished: %d placed or present, %d skipped. Extras pass: %d task(s)", done, skippedN, extrasTasks.size()));
            return;
        }
        state = State.DONE;
        msg(String.format("finished: %d placed or present, %d skipped%s", done, skippedN, skippedN > 0 ? " (/ab skipped)" : ""));
    }

    private void finishExtras() {
        releaseInput();
        state = State.DONE;
        msg(String.format("extras: %d of %d done%s", extras.ok(), extras.total(), extras.failures().isEmpty() ? "" : ", failures:"));
        int shown = 0;
        for (String f : extras.failures()) {
            if (shown++ >= 8) break;
            msg("  " + f);
        }
        msg(String.format("finished: %d placed or present, %d skipped", done, skippedN));
    }

    // ---------------------------------------------------------------- restock

    private void requestRestock(boolean force) {
        if (au == null || mc.player == null || mc.player.isCreative()) return;
        Map<Item, Integer> need = Planner.needs(plan, resolved, au);
        Map<Item, Integer> shortage = new LinkedHashMap<>();
        for (Map.Entry<Item, Integer> e : need.entrySet()) {
            int have = Stacks.count(mc.player, e.getKey());
            if (e.getValue() > have) shortage.put(e.getKey(), e.getValue() - have);
        }
        if (!force) shortage.keySet().removeIf(unavailable::contains);
        if (shortage.isEmpty()) return;
        pendingRestock = shortage;
        mover.cancel(mc.player);
        if (logistics.hasIndex()) {
            beginRestock();
        } else {
            logistics.startIndex(mc.world, mc.player.getBlockPos());
            state = State.INDEXING;
        }
    }

    private void beginRestock() {
        Map<Item, Integer> s = pendingRestock;
        pendingRestock = null;
        if (s == null) {
            state = State.BUILDING;
            return;
        }
        restockWanted = new HashSet<>(s.keySet());
        if (!logistics.startRestock(mc.player, mc.player.getBlockPos(), s)) {
            unavailable.addAll(restockWanted);
            msg("restock: no indexed container or inventory shulker holds " + names(restockWanted));
            state = State.BUILDING;
            return;
        }
        state = State.RESTOCKING;
        msg("restocking " + s.size() + " item type(s)");
    }

    private void indexTick(ClientPlayerEntity p, ClientWorld w) {
        if (logistics.tick(mc, p, w) == Logistics.Status.RUNNING) return;
        if (pendingRestock == null) {
            reportMaterials();
            state = State.BUILDING;
        } else {
            beginRestock();
        }
    }

    private void restockTick(ClientPlayerEntity p, ClientWorld w) {
        if (logistics.tick(mc, p, w) == Logistics.Status.RUNNING) return;
        if (logistics.taken() == 0) {
            unavailable.addAll(restockWanted);
            msg("restock took nothing for " + names(restockWanted));
        } else {
            msg("restock took " + logistics.taken() + " item(s)");
        }
        supervisor.touch(tick);
        state = State.BUILDING;
    }

    private static String names(Set<Item> items) {
        return items.stream().map(i -> Registries.ITEM.getId(i).getPath()).collect(Collectors.joining(", "));
    }

    private void reportMaterials() {
        if (plan == null || mc.player == null) return;
        Map<Item, Integer> need = Planner.needs(plan, resolved, null);
        int short_ = 0;
        List<String> lines = new ArrayList<>();
        for (Map.Entry<Item, Integer> e : need.entrySet()) {
            int have = Stacks.count(mc.player, e.getKey()) + (logistics != null ? logistics.knownCount(e.getKey()) : 0);
            if (have < e.getValue()) {
                short_++;
                if (lines.size() < 10) {
                    lines.add(Registries.ITEM.getId(e.getKey()).getPath() + ": need " + e.getValue() + ", have " + have);
                }
            }
        }
        msg(need.size() + " item type(s) needed, " + short_ + " short" + (mc.player.isCreative() ? " (creative: materials ignored)" : "")
                + ". Extras items (buckets, minecarts, boats, armor stands, filter items) are not counted here.");
        for (String l : lines) msg("  " + l);
    }

    // ---------------------------------------------------------------- supervisor

    private String inventorySummary(ClientPlayerEntity p) {
        Map<String, Integer> m = new HashMap<>();
        for (int i = 0; i < 36; i++) {
            ItemStack s = p.getInventory().getStack(i);
            if (!s.isEmpty()) m.merge(Registries.ITEM.getId(s.getItem()).getPath(), s.getCount(), Integer::sum);
        }
        return m.entrySet().stream()
                .sorted((a, b) -> Integer.compare(b.getValue(), a.getValue()))
                .limit(8)
                .map(e -> e.getKey() + "x" + e.getValue())
                .collect(Collectors.joining(", "));
    }

    private void fireSupervisor(ClientPlayerEntity p) {
        if (plan == null) return;
        List<BlockPos> errs = new ArrayList<>();
        for (int k = 0; k < errCount; k++) errs.add(plan.bp.blockPos(errIdx[k]));
        if (errs.isEmpty() && au != null) {
            for (int k = cursor; k < au.length && errs.size() < 3; k++) {
                if (!resolved.get(au[k])) errs.add(plan.bp.blockPos(au[k]));
            }
        }
        String around = "player " + p.getBlockPos().toShortString() + ", unit " + (activeNo + 1) + "/" + plan.units.size()
                + ", moving=" + (mover.goal() != null) + ", sneaking=" + p.isSneaking();
        Supervisor.StallContext ctx = new Supervisor.StallContext(lastReason, errs, inventorySummary(p), around, activeNo);
        msg("stall: " + lastReason + (errs.isEmpty() ? "" : " at " + errs.get(0).toShortString()));
        supervisor.decide(ctx, cfg, d -> applyDecision(d, ctx));
    }

    private void applyDecision(Supervisor.Decision d, Supervisor.StallContext ctx) {
        if (state != State.BUILDING || plan == null || mc.player == null || mc.world == null) return;
        BlockPos pos = d.pos();
        int idx = pos == null ? -1 : plan.bp.indexAt(pos.asLong());
        msg("supervisor[" + d.source() + "]: " + d.action().id + (pos == null ? "" : " @ " + pos.toShortString()));
        switch (d.action()) {
            case FORCE_RESTOCK:
                requestRestock(true);
                break;
            case DEFER_ZONE:
                deferActive();
                break;
            case SKIP_BLOCK:
                if (idx >= 0) {
                    skip(idx, "supervisor:" + ctx.reason().name().toLowerCase());
                } else if (au != null) {
                    for (int k = cursor; k < au.length; k++) {
                        if (!resolved.get(au[k])) {
                            skip(au[k], "supervisor:" + ctx.reason().name().toLowerCase());
                            break;
                        }
                    }
                }
                break;
            case CLEAR_OBSTRUCTION:
                if (pos != null && (idx >= 0 || tempScaffold.contains(pos))) queueBreak(pos);
                break;
            case BUILD_TEMP_SCAFFOLD:
                scaffoldNear(pos != null ? Vec3d.ofCenter(pos) : Geo.pos(mc.player));
                break;
            case CLEAR_TEMP_SCAFFOLD:
                clearScaffold();
                break;
            case BREACH_AND_SEAL:
                if (idx < 0 || !breachFor(idx)) msg("breach not possible here");
                break;
            default:
                break;
        }
    }

    private BlockPos blockerOf(ClientWorld w, ClientPlayerEntity p, PlacementSolver.Job job) {
        BlockHitResult hr = w.raycast(new RaycastContext(Geo.eye(p), job.hit(),
                RaycastContext.ShapeType.COLLIDER, RaycastContext.FluidHandling.NONE, p));
        if (hr.getType() != HitResult.Type.BLOCK) return null;
        BlockPos b = hr.getBlockPos();
        return b.equals(job.support()) ? null : b;
    }

    /** Opens one built blueprint block in the active unit; it is re-placed after the target (delayed retry). */
    private boolean breachBlocker(int target, BlockPos blocker) {
        int bi = plan.bp.indexAt(blocker.asLong());
        if (bi < 0 || plan.unitOf[bi] != activeNo || !resolved.get(bi) || skipped.containsKey(bi)) return false;
        markUnresolved(bi);
        retryAt[bi] = tick + 80;
        queueBreak(blocker);
        msg("breach: opening " + blocker.toShortString() + " to place " + plan.bp.blockPos(target).toShortString());
        return true;
    }

    private boolean breachFor(int i) {
        ClientPlayerEntity p = mc.player;
        ClientWorld w = mc.world;
        Item item = plan.itemByPal[plan.bp.pal[i]];
        ItemStack stack = p.isCreative() ? new ItemStack(item) : Stacks.stackOf(p, item);
        if (stack.isEmpty()) return false;
        PlacementSolver.Job job = PlacementSolver.solve(w, p, plan.bp.blockPos(i), plan.bp.state(i), stack, cfg.ignored, null, 0);
        if (job == null) return false;
        BlockPos blocker = blockerOf(w, p, job);
        return blocker != null && breachBlocker(i, blocker);
    }

    private void scaffoldNear(Vec3d focus) {
        ClientPlayerEntity p = mc.player;
        ClientWorld w = mc.world;
        Identifier id = Identifier.tryParse(cfg.scaffoldBlock);
        if (id == null || !Registries.BLOCK.containsId(id)) {
            msg("scaffoldBlock is not a block id: " + cfg.scaffoldBlock);
            return;
        }
        Block block = Registries.BLOCK.get(id);
        Item item = block.asItem();
        if (item == Items.AIR || (!p.isCreative() && Stacks.count(p, item) == 0)) {
            msg("no scaffold blocks in the inventory");
            return;
        }
        double reach = p.getBlockInteractionRange() - cfg.reachMargin;
        BlockPos cell = Mover.findStand(w, focus, reach, cfg.standSearchRadius, this::pendingCell, Geo.pos(p), true);
        if (cell == null) {
            msg("no scaffold cell near " + BlockPos.ofFloored(focus).toShortString());
            return;
        }
        BlockPos floor = cell.down();
        if (plan.bp.indexAt(floor.asLong()) >= 0) {
            msg("scaffold floor is a blueprint cell, not placing");
            return;
        }
        BlockState fs = w.getBlockState(floor);
        if (!fs.isAir() && !fs.isReplaceable()) {
            if (mover.enabled()) mover.goTo(p, cell);
            return;
        }
        ItemStack stack = p.isCreative() ? new ItemStack(item) : Stacks.stackOf(p, item);
        PlacementSolver.Job job = PlacementSolver.solve(w, p, floor, block.getDefaultState(), stack, cfg.ignored, Geo.eye(p), reach);
        if (job == null) {
            msg("scaffold cell not placeable from here");
            return;
        }
        if (!Stacks.equip(mc, p, item, cfg.builderHotbarSlot)) return;
        ActionResult r = mc.interactionManager.interactBlock(p, Hand.MAIN_HAND,
                new BlockHitResult(job.hit(), job.side(), job.support(), false));
        if (r.isAccepted()) {
            tempScaffold.add(floor.toImmutable());
            msg("scaffold at " + floor.toShortString());
            if (mover.enabled()) mover.goTo(p, cell);
        }
    }

    private void clearScaffold() {
        for (BlockPos b : tempScaffold) queueBreak(b);
        tempScaffold.clear();
    }

    // ---------------------------------------------------------------- checkpoint

    private void saveCheckpoint() {
        if (plan == null || sessionName == null || schematic == null || origin == null) return;
        Checkpoint.State s = new Checkpoint.State();
        s.schematic = schematic.toString();
        s.ox = origin.getX();
        s.oy = origin.getY();
        s.oz = origin.getZ();
        s.total = plan.bp.size();
        s.resolved = Base64.getEncoder().encodeToString(resolved.toByteArray());
        for (Map.Entry<Integer, String> e : skipped.entrySet()) {
            Checkpoint.Skipped k = new Checkpoint.Skipped();
            BlockPos b = plan.bp.blockPos(e.getKey());
            k.index = e.getKey();
            k.x = b.getX();
            k.y = b.getY();
            k.z = b.getZ();
            k.reason = e.getValue();
            s.skipped.add(k);
        }
        s.savedAt = System.currentTimeMillis();
        Checkpoint.save(sessionName, s);
    }
}
