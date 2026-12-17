package phlynh.autobuilder.planner;

import it.unimi.dsi.fastutil.longs.LongArrayList;
import net.minecraft.block.BlockState;
import net.minecraft.block.enums.SlabType;
import net.minecraft.item.Item;
import net.minecraft.state.property.Properties;
import net.minecraft.util.math.BlockPos;
import phlynh.autobuilder.config.BuilderConfig;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

public final class Planner {
    public record Unit(long zone, int phase, int[] idx) {}

    public static final class Plan {
        public final Blueprint bp;
        public final List<Unit> units;
        public final Item[] itemByPal;
        public final int[] countByPal;
        public final BlockClassifier.Kind[] kindByPal;
        public final int[] unitOf;

        Plan(Blueprint bp, List<Unit> units, Item[] itemByPal, int[] countByPal, BlockClassifier.Kind[] kindByPal, int[] unitOf) {
            this.bp = bp;
            this.units = units;
            this.itemByPal = itemByPal;
            this.countByPal = countByPal;
            this.kindByPal = kindByPal;
            this.unitOf = unitOf;
        }

        public BlockClassifier.Kind kind(int i) {
            return kindByPal[bp.pal[i]];
        }
    }

    private Planner() {}

    private static LongArrayList[] newBuckets() {
        LongArrayList[] b = new LongArrayList[BlockClassifier.Phase.values().length];
        for (int i = 0; i < b.length; i++) b[i] = new LongArrayList();
        return b;
    }

    private static long zoneKey(BuilderConfig cfg, int x, int y, int z, int minX, int minY, int minZ) {
        long layer = cfg.zoneLayerHeight > 0 ? Math.floorDiv(y - minY, cfg.zoneLayerHeight) : 0;
        long tx = cfg.zoneTile > 0 ? Math.floorDiv(x - minX, cfg.zoneTile) : 0;
        long tz = cfg.zoneTile > 0 ? Math.floorDiv(z - minZ, cfg.zoneTile) : 0;
        return (layer << 40) | (tx << 20) | tz;
    }

    public static Plan plan(Blueprint bp, BuilderConfig cfg, BlockPos entrance) {
        int n = bp.size();
        if (n >= (1 << SortKey.IDX_BITS)) throw new IllegalArgumentException("blueprint too large: " + n);

        int pc = bp.palette.length;
        Item[] item = new Item[pc];
        int[] cnt = new int[pc];
        BlockClassifier.Kind[] kind = new BlockClassifier.Kind[pc];
        BlockClassifier.Phase[] phase = new BlockClassifier.Phase[pc];
        for (int k = 0; k < pc; k++) {
            BlockState s = bp.palette[k];
            item[k] = s.getBlock().asItem();
            cnt[k] = (s.contains(Properties.SLAB_TYPE) && s.get(Properties.SLAB_TYPE) == SlabType.DOUBLE) ? 2 : 1;
            kind[k] = BlockClassifier.kind(s, item[k]);
            phase[k] = BlockClassifier.phase(s);
        }

        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
        for (int i = 0; i < n; i++) {
            long p = bp.pos[i];
            minX = Math.min(minX, BlockPos.unpackLongX(p));
            minY = Math.min(minY, BlockPos.unpackLongY(p));
            minZ = Math.min(minZ, BlockPos.unpackLongZ(p));
        }

        TreeMap<Long, LongArrayList[]> zones = new TreeMap<>();
        for (int i = 0; i < n; i++) {
            long p = bp.pos[i];
            int x = BlockPos.unpackLongX(p), y = BlockPos.unpackLongY(p), z = BlockPos.unpackLongZ(p);
            long zk = zoneKey(cfg, x, y, z, minX, minY, minZ);
            LongArrayList[] b = zones.computeIfAbsent(zk, k -> newBuckets());
            long dx = x - entrance.getX(), dz = z - entrance.getZ();
            b[phase[bp.pal[i]].ordinal()].add(SortKey.pack(y - minY, dx * dx + dz * dz, i));
        }

        List<Unit> units = new ArrayList<>();
        for (Map.Entry<Long, LongArrayList[]> ze : zones.entrySet()) {
            LongArrayList[] b = ze.getValue();
            for (int ph = 0; ph < b.length; ph++) {
                if (b[ph].isEmpty()) continue;
                long[] a = b[ph].toLongArray();
                Arrays.sort(a);
                int[] idx = new int[a.length];
                for (int k = 0; k < a.length; k++) idx[k] = SortKey.index(a[k]);
                units.add(new Unit(ze.getKey(), ph, idx));
            }
        }
        if ("global".equals(cfg.phaseScope)) units.sort(Comparator.comparingInt(Unit::phase));

        int[] unitOf = new int[n];
        for (int u = 0; u < units.size(); u++) {
            for (int i : units.get(u).idx()) unitOf[i] = u;
        }
        return new Plan(bp, units, item, cnt, kind, unitOf);
    }

    /** Items still needed for unresolved NORMAL blocks; {@code only} null means the whole plan. */
    public static Map<Item, Integer> needs(Plan plan, BitSet resolved, int[] only) {
        Map<Item, Integer> m = new LinkedHashMap<>();
        if (only == null) {
            for (int i = 0; i < plan.bp.size(); i++) add(plan, resolved, m, i);
        } else {
            for (int i : only) add(plan, resolved, m, i);
        }
        return m;
    }

    private static void add(Plan plan, BitSet resolved, Map<Item, Integer> m, int i) {
        int pal = plan.bp.pal[i];
        if (resolved.get(i) || plan.kindByPal[pal] != BlockClassifier.Kind.NORMAL) return;
        m.merge(plan.itemByPal[pal], plan.countByPal[pal], Integer::sum);
    }
}
