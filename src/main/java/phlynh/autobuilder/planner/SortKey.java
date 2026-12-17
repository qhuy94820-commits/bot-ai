package phlynh.autobuilder.planner;

/** Packs (height asc, distance-from-entrance desc, index) into one sortable long. Pure Java. */
public final class SortKey {
    public static final int IDX_BITS = 26;
    public static final long IDX_MASK = (1L << IDX_BITS) - 1;
    public static final int DIST_MAX = (1 << 25) - 1;

    private SortKey() {}

    public static long pack(int yRel, long distSq, int idx) {
        long y = Math.max(0, Math.min(4095, yRel));
        long d = Math.max(0, Math.min(DIST_MAX, distSq));
        return (y << 51) | ((DIST_MAX - d) << IDX_BITS) | idx;
    }

    public static int index(long key) {
        return (int) (key & IDX_MASK);
    }
}
