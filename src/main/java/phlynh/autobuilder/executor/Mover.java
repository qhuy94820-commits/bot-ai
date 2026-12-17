package phlynh.autobuilder.executor;

import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.block.BlockState;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import phlynh.autobuilder.config.BuilderConfig;

import java.util.function.LongPredicate;

public final class Mover {
    public enum Status { IDLE, MOVING, ARRIVED, TIMEOUT }

    private static final double EYE_HEIGHT = 1.62;

    private final boolean enabled;
    private final String prefix;
    private final int timeout;
    private BlockPos goal;
    private int ticks;

    public Mover(BuilderConfig cfg) {
        this.enabled = "baritone".equals(cfg.moverMode) && FabricLoader.getInstance().isModLoaded(cfg.baritoneModId);
        this.prefix = cfg.baritonePrefix;
        this.timeout = cfg.moveTimeoutTicks;
    }

    public boolean enabled() {
        return enabled;
    }

    public BlockPos goal() {
        return goal;
    }

    public boolean goTo(ClientPlayerEntity p, BlockPos stand) {
        if (!enabled) return false;
        goal = stand;
        ticks = 0;
        p.networkHandler.sendChatMessage(prefix + "goto " + stand.getX() + " " + stand.getY() + " " + stand.getZ());
        return true;
    }

    public Status tick(ClientPlayerEntity p) {
        if (goal == null) return Status.IDLE;
        double dx = p.getX() - (goal.getX() + 0.5);
        double dz = p.getZ() - (goal.getZ() + 0.5);
        double dy = p.getY() - goal.getY();
        if (dx * dx + dz * dz <= 1.0 && Math.abs(dy) < 1.2) {
            goal = null;
            return Status.ARRIVED;
        }
        if (++ticks > timeout) {
            cancel(p);
            return Status.TIMEOUT;
        }
        return Status.MOVING;
    }

    public void cancel(ClientPlayerEntity p) {
        if (goal != null && enabled && p != null) p.networkHandler.sendChatMessage(prefix + "cancel");
        goal = null;
    }

    /**
     * Picks a standable cell (feet and head free, solid floor unless relaxFloor) whose eye position is within
     * reach of focus, closest to from. Cells for which blocked returns true are never chosen.
     */
    public static BlockPos findStand(ClientWorld w, Vec3d focus, double reach, int radius, LongPredicate blocked,
                                     Vec3d from, boolean relaxFloor) {
        BlockPos c = BlockPos.ofFloored(focus);
        BlockPos best = null;
        double bestScore = Double.MAX_VALUE;
        BlockPos.Mutable m = new BlockPos.Mutable();
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dy = -radius; dy <= radius; dy++) {
                for (int dz = -radius; dz <= radius; dz++) {
                    int x = c.getX() + dx, y = c.getY() + dy, z = c.getZ() + dz;
                    if (blocked.test(BlockPos.asLong(x, y, z)) || blocked.test(BlockPos.asLong(x, y + 1, z))) continue;
                    m.set(x, y, z);
                    if (!passable(w, m)) continue;
                    m.set(x, y + 1, z);
                    if (!passable(w, m)) continue;
                    m.set(x, y - 1, z);
                    if (!relaxFloor && !w.getBlockState(m).isSideSolidFullSquare(w, m, Direction.UP)) continue;
                    double ex = x + 0.5 - focus.x, ey = y + EYE_HEIGHT - focus.y, ez = z + 0.5 - focus.z;
                    if (ex * ex + ey * ey + ez * ez > reach * reach) continue;
                    double fx = x + 0.5 - from.x, fy = y - from.y, fz = z + 0.5 - from.z;
                    double score = fx * fx + fy * fy + fz * fz;
                    if (score < bestScore) {
                        bestScore = score;
                        best = new BlockPos(x, y, z);
                    }
                }
            }
        }
        return best;
    }

    private static boolean passable(ClientWorld w, BlockPos pos) {
        BlockState s = w.getBlockState(pos);
        return s.getCollisionShape(w, pos).isEmpty() && s.getFluidState().isEmpty();
    }
}
