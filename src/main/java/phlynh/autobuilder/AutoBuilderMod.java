package phlynh.autobuilder;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.MinecraftClient;
import net.minecraft.util.math.BlockPos;
import phlynh.autobuilder.config.BuilderConfig;
import phlynh.autobuilder.executor.Builder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static net.fabricmc.fabric.api.client.command.v2.ClientCommandManager.argument;
import static net.fabricmc.fabric.api.client.command.v2.ClientCommandManager.literal;

public final class AutoBuilderMod implements ClientModInitializer {
    private static boolean registered;

    @Override
    public void onInitializeClient() {
        init();
    }

    /** Safe to call from an existing client initializer; registers once. */
    public static synchronized void init() {
        if (registered) return;
        registered = true;
        BuilderConfig.get();
        ClientTickEvents.END_CLIENT_TICK.register(client -> Builder.get().tick());
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> Builder.get().onDisconnect());
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> dispatcher.register(
                literal("ab")
                        .then(loadTree("load", false))
                        .then(loadTree("loadfresh", true))
                        .then(literal("clone")
                                .then(argument("dx", IntegerArgumentType.integer())
                                        .then(argument("dy", IntegerArgumentType.integer())
                                                .then(argument("dz", IntegerArgumentType.integer())
                                                        .then(argument("count", IntegerArgumentType.integer(1, 64))
                                                                .executes(c -> {
                                                                    Builder.get().cloneModule(
                                                                            IntegerArgumentType.getInteger(c, "dx"),
                                                                            IntegerArgumentType.getInteger(c, "dy"),
                                                                            IntegerArgumentType.getInteger(c, "dz"),
                                                                            IntegerArgumentType.getInteger(c, "count"));
                                                                    return 1;
                                                                }))))))
                        .then(literal("start").executes(c -> run(() -> Builder.get().start())))
                        .then(literal("extras").executes(c -> run(() -> Builder.get().runExtras())))
                        .then(literal("pause").executes(c -> run(() -> Builder.get().pause())))
                        .then(literal("resume").executes(c -> run(() -> Builder.get().resume())))
                        .then(literal("stop").executes(c -> run(() -> Builder.get().stop())))
                        .then(literal("save").executes(c -> run(() -> Builder.get().save())))
                        .then(literal("materials").executes(c -> run(() -> Builder.get().materials())))
                        .then(literal("skipped").executes(c -> run(() -> Builder.get().skippedReport())))
                        .then(literal("reload").executes(c -> run(() -> Builder.get().reloadConfig())))
                        .then(literal("status").executes(c -> run(() -> Builder.get().msg(Builder.get().status()))))
                        .then(literal("ai")
                                .then(literal("on").executes(c -> run(() -> Builder.get().setAi(true))))
                                .then(literal("off").executes(c -> run(() -> Builder.get().setAi(false)))))));
    }

    private static int run(Runnable r) {
        r.run();
        return 1;
    }

    private static LiteralArgumentBuilder<FabricClientCommandSource> loadTree(String name, boolean fresh) {
        return literal(name).then(argument("file", StringArgumentType.string())
                .executes(c -> load(StringArgumentType.getString(c, "file"), null, fresh))
                .then(argument("x", IntegerArgumentType.integer())
                        .then(argument("y", IntegerArgumentType.integer())
                                .then(argument("z", IntegerArgumentType.integer())
                                        .executes(c -> load(StringArgumentType.getString(c, "file"),
                                                new BlockPos(IntegerArgumentType.getInteger(c, "x"),
                                                        IntegerArgumentType.getInteger(c, "y"),
                                                        IntegerArgumentType.getInteger(c, "z")), fresh))))));
    }

    private static int load(String name, BlockPos origin, boolean fresh) {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.player == null) return 0;
        Path file = resolve(name);
        if (file == null) {
            Builder.get().msg("schematic not found: " + name
                    + " (looked in the game's schematics folder and config/phlynh-autobuilder/schematics)");
            return 0;
        }
        Builder.get().load(file, origin != null ? origin : mc.player.getBlockPos(), fresh);
        return 1;
    }

    private static Path resolve(String name) {
        try {
            List<Path> candidates = List.of(
                    Path.of(name),
                    FabricLoader.getInstance().getGameDir().resolve("schematics").resolve(name),
                    BuilderConfig.dir().resolve("schematics").resolve(name));
            for (Path c : candidates) {
                if (Files.isRegularFile(c)) return c;
            }
            for (Path c : candidates) {
                Path withExt = c.resolveSibling(c.getFileName() + ".litematic");
                if (Files.isRegularFile(withExt)) return withExt;
            }
        } catch (RuntimeException e) {
            return null;
        }
        return null;
    }
}
