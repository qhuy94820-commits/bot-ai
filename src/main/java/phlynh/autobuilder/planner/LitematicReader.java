package phlynh.autobuilder.planner;

import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.registry.Registries;
import net.minecraft.state.property.Property;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

public final class LitematicReader {
    public record Result(Blueprint blueprint, List<String> unknownBlocks, int regions, Extras extras) {}

    private LitematicReader() {}

    @SuppressWarnings("unchecked")
    private static Map<String, Object> cast(Object o) {
        return (Map<String, Object>) o;
    }

    private static String pathOf(String id) {
        int c = id.indexOf(':');
        return c >= 0 ? id.substring(c + 1) : id;
    }

    private static Extras.Kind entityKind(String id) {
        String p = pathOf(id);
        if (p.equals("armor_stand")) return Extras.Kind.ARMOR_STAND;
        if (p.endsWith("minecart")) return Extras.Kind.MINECART;
        if (p.endsWith("_boat") || p.endsWith("_raft")) return Extras.Kind.BOAT;
        return null;
    }

    public static Result read(Path file) throws IOException {
        Map<String, Object> root = Nbt.readGzip(file);
        Map<String, Object> regions = Nbt.compound(root, "Regions");

        List<BlockState> palette = new ArrayList<>();
        Map<BlockState, Integer> paletteIndex = new HashMap<>();
        Set<String> unknown = new LinkedHashSet<>();
        List<Extras.Task> tasks = new ArrayList<>();
        int ignoredEntities = 0;
        long[] outPos = new long[1024];
        int[] outPal = new int[1024];
        int n = 0;
        int regionCount = 0;

        for (Map.Entry<String, Object> e : regions.entrySet()) {
            if (!(e.getValue() instanceof Map<?, ?>)) continue;
            Map<String, Object> r = cast(e.getValue());
            Map<String, Object> p = Nbt.compound(r, "Position");
            Map<String, Object> s = Nbt.compound(r, "Size");
            int sx = Nbt.intOf(s, "x"), sy = Nbt.intOf(s, "y"), sz = Nbt.intOf(s, "z");
            int ax = Math.abs(sx), ay = Math.abs(sy), az = Math.abs(sz);
            if (ax == 0 || ay == 0 || az == 0) continue;
            long volume = (long) ax * ay * az;
            if (volume > (1L << 28)) throw new IOException("region '" + e.getKey() + "' too large: " + volume);
            int posX = Nbt.intOf(p, "x"), posY = Nbt.intOf(p, "y"), posZ = Nbt.intOf(p, "z");
            int minX = posX + (sx < 0 ? sx + 1 : 0);
            int minY = posY + (sy < 0 ? sy + 1 : 0);
            int minZ = posZ + (sz < 0 ? sz + 1 : 0);

            List<Object> palNbt = Nbt.list(r, "BlockStatePalette");
            if (palNbt.isEmpty()) continue;
            int[] map = new int[palNbt.size()];
            for (int k = 0; k < map.length; k++) {
                BlockState st = toState(cast(palNbt.get(k)), unknown);
                if (st == null || st.isAir()) {
                    map[k] = -1;
                } else {
                    Integer gi = paletteIndex.get(st);
                    if (gi == null) {
                        gi = palette.size();
                        palette.add(st);
                        paletteIndex.put(st, gi);
                    }
                    map[k] = gi;
                }
            }

            long[] data = Nbt.longs(r, "BlockStates");
            int bits = PackedArray.bitsFor(palNbt.size());
            if (data.length < PackedArray.wordsNeeded(volume, bits)) {
                throw new IOException("BlockStates too short in region '" + e.getKey() + "'");
            }
            for (long i = 0; i < volume; i++) {
                int idx = PackedArray.get(data, bits, i);
                if (idx >= map.length) throw new IOException("palette index " + idx + " out of range in region '" + e.getKey() + "'");
                int g = map[idx];
                if (g < 0) continue;
                if (n == outPos.length) {
                    outPos = Arrays.copyOf(outPos, n * 2);
                    outPal = Arrays.copyOf(outPal, n * 2);
                }
                outPos[n] = BlockPos.asLong(minX + PackedArray.x(i, ax), minY + PackedArray.y(i, ax, az), minZ + PackedArray.z(i, ax, az));
                outPal[n] = g;
                n++;
            }
            regionCount++;

            // Tile entity coordinates are region-local (min corner based), same as block coordinates.
            if (r.get("TileEntities") instanceof List<?> tiles) {
                for (Object to : tiles) {
                    if (!(to instanceof Map<?, ?>)) continue;
                    Map<String, Object> t = cast(to);
                    if (!(t.get("Items") instanceof List<?> items) || items.isEmpty() || !(t.get("id") instanceof String tid)) continue;
                    List<Extras.StackSpec> specs = new ArrayList<>();
                    for (Object io : items) {
                        if (!(io instanceof Map<?, ?>)) continue;
                        Map<String, Object> im = cast(io);
                        if (!(im.get("id") instanceof String iid) || !(im.get("Slot") instanceof Number slot)) continue;
                        int count = im.get("count") instanceof Number c1 ? c1.intValue()
                                : (im.get("Count") instanceof Number c2 ? c2.intValue() : 1);
                        specs.add(new Extras.StackSpec(slot.intValue(), iid, count));
                    }
                    if (specs.isEmpty()) continue;
                    BlockPos bp = new BlockPos(minX + Nbt.intOf(t, "x"), minY + Nbt.intOf(t, "y"), minZ + Nbt.intOf(t, "z"));
                    tasks.add(new Extras.Task(Extras.Kind.FILL, bp.asLong(), bp.getX() + 0.5, bp.getY() + 0.5, bp.getZ() + 0.5,
                            pathOf(tid), 0f, specs));
                }
            }

            // Entity positions are taken relative to the region Position (equals the min corner for positive sizes).
            if (r.get("Entities") instanceof List<?> ents) {
                for (Object eo : ents) {
                    if (!(eo instanceof Map<?, ?>)) continue;
                    Map<String, Object> em = cast(eo);
                    if (!(em.get("id") instanceof String eid)) continue;
                    Extras.Kind kind = entityKind(eid);
                    if (kind == null) {
                        ignoredEntities++;
                        continue;
                    }
                    if (!(em.get("Pos") instanceof List<?> pl) || pl.size() != 3
                            || !(pl.get(0) instanceof Number px) || !(pl.get(1) instanceof Number py) || !(pl.get(2) instanceof Number pz)) {
                        ignoredEntities++;
                        continue;
                    }
                    float yaw = 0f;
                    if (em.get("Rotation") instanceof List<?> rl && !rl.isEmpty() && rl.get(0) instanceof Number ry) yaw = ry.floatValue();
                    double x = posX + px.doubleValue(), y = posY + py.doubleValue(), z = posZ + pz.doubleValue();
                    BlockPos bp = BlockPos.ofFloored(x, y, z);
                    tasks.add(new Extras.Task(kind, bp.asLong(), x, y, z, eid, yaw, List.of()));
                }
            }
        }

        Blueprint bp = new Blueprint(palette.toArray(new BlockState[0]), Arrays.copyOf(outPos, n), Arrays.copyOf(outPal, n));
        return new Result(bp, new ArrayList<>(unknown), regionCount, new Extras(tasks, ignoredEntities));
    }

    private static BlockState toState(Map<String, Object> entry, Set<String> unknown) {
        Object nameObj = entry.get("Name");
        if (!(nameObj instanceof String name)) return null;
        Identifier id = Identifier.tryParse(name);
        if (id == null || !Registries.BLOCK.containsId(id)) {
            if (unknown.size() < 64) unknown.add(name);
            return null;
        }
        Block block = Registries.BLOCK.get(id);
        BlockState state = block.getDefaultState();
        if (entry.get("Properties") instanceof Map<?, ?> props) {
            for (Map.Entry<?, ?> pe : props.entrySet()) {
                Property<?> prop = block.getStateManager().getProperty(String.valueOf(pe.getKey()));
                if (prop != null) state = apply(state, prop, String.valueOf(pe.getValue()));
            }
        }
        return state;
    }

    private static <T extends Comparable<T>> BlockState apply(BlockState s, Property<T> prop, String value) {
        Optional<T> parsed = prop.parse(value);
        return parsed.isPresent() ? s.with(prop, parsed.get()) : s;
    }
}
