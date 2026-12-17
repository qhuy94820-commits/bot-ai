package phlynh.autobuilder.planner;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import net.minecraft.block.BlockState;
import net.minecraft.util.math.BlockPos;

public final class Blueprint {
    public final BlockState[] palette;
    public final long[] pos;
    public final int[] pal;
    private Long2IntOpenHashMap lookup;

    public Blueprint(BlockState[] palette, long[] pos, int[] pal) {
        if (pos.length != pal.length) throw new IllegalArgumentException("pos/pal length mismatch");
        this.palette = palette;
        this.pos = pos;
        this.pal = pal;
    }

    public int size() {
        return pos.length;
    }

    public BlockState state(int i) {
        return palette[pal[i]];
    }

    public BlockPos blockPos(int i) {
        return BlockPos.fromLong(pos[i]);
    }

    public synchronized int indexAt(long packed) {
        if (lookup == null) {
            lookup = new Long2IntOpenHashMap(pos.length * 2);
            lookup.defaultReturnValue(-1);
            for (int i = 0; i < pos.length; i++) lookup.put(pos[i], i);
        }
        return lookup.get(packed);
    }

    public Blueprint translated(int dx, int dy, int dz) {
        long[] np = new long[pos.length];
        for (int i = 0; i < np.length; i++) {
            long p = pos[i];
            np[i] = BlockPos.asLong(BlockPos.unpackLongX(p) + dx, BlockPos.unpackLongY(p) + dy, BlockPos.unpackLongZ(p) + dz);
        }
        return new Blueprint(palette, np, pal);
    }

    public Blueprint cloned(int dx, int dy, int dz, int count) {
        int n = pos.length;
        if (count < 1 || (long) n * count > (1L << 26)) throw new IllegalArgumentException("clone size out of range");
        long[] np = new long[n * count];
        int[] npal = new int[n * count];
        for (int k = 0; k < count; k++) {
            for (int i = 0; i < n; i++) {
                long p = pos[i];
                np[k * n + i] = BlockPos.asLong(BlockPos.unpackLongX(p) + dx * k,
                        BlockPos.unpackLongY(p) + dy * k, BlockPos.unpackLongZ(p) + dz * k);
            }
            System.arraycopy(pal, 0, npal, k * n, n);
        }
        return new Blueprint(palette, np, npal);
    }
}
