package phlynh.autobuilder.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class BuilderConfig {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static BuilderConfig instance;

    // placement
    public int placePerTick = 3;
    public int verifyDelayTicks = 3;
    public int maxRetries = 4;
    public double reachMargin = 0.4;
    public int scanWindow = 4096;
    public boolean fixWrongState = true;
    public boolean sneakWhilePlacing = true;
    public int builderHotbarSlot = 8;
    public boolean requireLineOfSight = false;
    public boolean breachEnabled = true;
    // 0 = unset. No codec ships in this build, see EasyPlaceCodec.
    public int easyPlaceProtocolVersion = 0;
    public String scaffoldBlock = "minecraft:cobblestone";
    public boolean autoTool = true;
    public List<String> ignoredProperties = new ArrayList<>(List.of(
            "powered", "power", "lit", "triggered", "waterlogged", "shape",
            "north", "east", "south", "west", "up", "down",
            "distance", "extended", "locked", "in_wall"));

    // planner
    public int zoneTile = 16;
    public int zoneLayerHeight = 0;
    public String phaseScope = "zone"; // "zone" | "global"

    // movement
    public String moverMode = "baritone"; // "baritone" | "none"
    public String baritoneModId = "baritone";
    public String baritonePrefix = "#";
    public int moveTimeoutTicks = 600;
    public int standSearchRadius = 3;

    // logistics
    public int chestScanRadius = 24;
    public int containerOpenWaitTicks = 6;
    public boolean shulkerUnpack = true;
    public int shulkerMaxPerRestock = 6;

    // extras (run after all blocks: container fills, minecarts, armor stands, liquids, boats)
    public boolean runExtras = true;
    public List<String> fillContainerIds = new ArrayList<>(List.of("hopper", "dropper", "dispenser"));

    // supervisor
    public int stallSeconds = 8;
    public int maxActionRepeat = 2;
    public boolean aiEnabled = false;
    public String aiEndpoint = "https://api.anthropic.com/v1/messages";
    public String aiModel = "";
    public String aiKeyEnv = "ANTHROPIC_API_KEY";
    public int aiTimeoutSeconds = 10;

    // checkpoint
    public int checkpointSeconds = 30;

    public transient Set<String> ignored = new HashSet<>();

    public static Path dir() {
        return FabricLoader.getInstance().getConfigDir().resolve("phlynh-autobuilder");
    }

    public static synchronized BuilderConfig get() {
        if (instance == null) instance = load();
        return instance;
    }

    public static synchronized BuilderConfig reload() {
        instance = load();
        return instance;
    }

    private static BuilderConfig load() {
        Path file = dir().resolve("config.json");
        BuilderConfig c = new BuilderConfig();
        try {
            Files.createDirectories(dir());
            if (Files.exists(file)) {
                BuilderConfig read = GSON.fromJson(Files.readString(file), BuilderConfig.class);
                if (read != null) c = read;
            }
            c.sanitize();
            Files.writeString(file, GSON.toJson(c));
        } catch (IOException | RuntimeException e) {
            c = new BuilderConfig();
            c.sanitize();
        }
        return c;
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    private void sanitize() {
        placePerTick = clamp(placePerTick, 1, 8);
        verifyDelayTicks = clamp(verifyDelayTicks, 1, 40);
        maxRetries = clamp(maxRetries, 1, 20);
        reachMargin = Math.max(0.0, Math.min(2.0, reachMargin));
        scanWindow = clamp(scanWindow, 16, 65536);
        builderHotbarSlot = clamp(builderHotbarSlot, 0, 8);
        zoneTile = clamp(zoneTile, 0, 1024);
        zoneLayerHeight = clamp(zoneLayerHeight, 0, 1024);
        if (!"zone".equals(phaseScope) && !"global".equals(phaseScope)) phaseScope = "zone";
        if (!"baritone".equals(moverMode) && !"none".equals(moverMode)) moverMode = "baritone";
        moveTimeoutTicks = clamp(moveTimeoutTicks, 40, 20000);
        standSearchRadius = clamp(standSearchRadius, 1, 6);
        chestScanRadius = clamp(chestScanRadius, 2, 64);
        containerOpenWaitTicks = clamp(containerOpenWaitTicks, 2, 40);
        shulkerMaxPerRestock = clamp(shulkerMaxPerRestock, 1, 8);
        stallSeconds = clamp(stallSeconds, 2, 120);
        maxActionRepeat = clamp(maxActionRepeat, 1, 10);
        aiTimeoutSeconds = clamp(aiTimeoutSeconds, 2, 60);
        checkpointSeconds = clamp(checkpointSeconds, 0, 3600);
        if (ignoredProperties == null) ignoredProperties = new ArrayList<>();
        if (fillContainerIds == null) fillContainerIds = new ArrayList<>();
        if (baritonePrefix == null || baritonePrefix.isEmpty()) baritonePrefix = "#";
        if (aiModel == null) aiModel = "";
        ignored = new HashSet<>(ignoredProperties);
    }
}
