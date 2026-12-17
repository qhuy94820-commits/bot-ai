package phlynh.autobuilder.planner;

/** Litematica bit-packed palette indices (entries may straddle two longs) and region index math. Pure Java. */
public final class PackedArray {
    private PackedArray() {}

    public static int bitsFor(int paletteSize) {
        return Math.max(2, 32 - Integer.numberOfLeadingZeros(Math.max(0, paletteSize - 1)));
    }

    public static long wordsNeeded(long count, int bits) {
        return (count * bits + 63) / 64;
    }

    public static int get(long[] data, int bits, long index) {
        long bitPos = index * bits;
        int w = (int) (bitPos >>> 6);
        int off = (int) (bitPos & 63);
        long v = data[w] >>> off;
        if (off + bits > 64) v |= data[w + 1] << (64 - off);
        return (int) (v & ((1L << bits) - 1));
    }

    public static void set(long[] data, int bits, long index, int value) {
        long bitPos = index * bits;
        int w = (int) (bitPos >>> 6);
        int off = (int) (bitPos & 63);
        long mask = (1L << bits) - 1;
        data[w] = (data[w] & ~(mask << off)) | (((long) value & mask) << off);
        if (off + bits > 64) {
            int rem = off + bits - 64;
            data[w + 1] = (data[w + 1] & ~((1L << rem) - 1)) | (((long) value & mask) >>> (64 - off));
        }
    }

    // index = (y * az + z) * ax + x, with ax/az the absolute region sizes
    public static int x(long i, int ax) {
        return (int) (i % ax);
    }

    public static int z(long i, int ax, int az) {
        return (int) ((i / ax) % az);
    }

    public static int y(long i, int ax, int az) {
        return (int) (i / ((long) ax * az));
    }
}
