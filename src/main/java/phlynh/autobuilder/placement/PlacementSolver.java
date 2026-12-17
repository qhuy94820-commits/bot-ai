package phlynh.autobuilder.placement;

import net.minecraft.block.BlockState;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.item.ItemPlacementContext;
import net.minecraft.item.ItemStack;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import phlynh.autobuilder.planner.BlockClassifier;

import java.util.Set;

public final class PlacementSolver {
    public record Job(BlockPos target, BlockPos support, Direction side, Vec3d hit, float yaw, float pitch, boolean needsRotation) {}

    private static final float[] YAWS = {0f, 90f, 180f, -90f};
    private static final float[] PITCHES = {0f, -90f, 90f};
    private static final double[] FACE_OFFSETS = {0.25, 0.75};

    private PlacementSolver() {}

    /**
     * Finds a click (support block, face, hit point, player rotation) for which the game's own
     * Block.getPlacementState yields the wanted state. eye == null disables the reach filter.
     */
    public static Job solve(ClientWorld w, ClientPlayerEntity p, BlockPos target, BlockState want, ItemStack stack,
                            Set<String> ignored, Vec3d eye, double reach) {
        float curYaw = p.getYaw();
        float curPitch = p.getPitch();
        for (Direction d : Direction.values()) {
            BlockPos support = target.offset(d);
            BlockState ss = w.getBlockState(support);
            if (ss.isAir() || ss.isReplaceable() || !ss.getFluidState().isEmpty()) continue;
            Direction side = d.getOpposite();
            for (double off : FACE_OFFSETS) {
                Vec3d hit = faceHit(support, side, off);
                if (eye != null && eye.squaredDistanceTo(hit) > reach * reach) continue;
                BlockHitResult hr = new BlockHitResult(hit, side, support, false);
                if (matches(w, p, hr, stack, want, target, ignored, curYaw, curPitch)) {
                    return new Job(target, support, side, hit, curYaw, curPitch, false);
                }
                for (float yaw : YAWS) {
                    for (float pitch : PITCHES) {
                        if (matches(w, p, hr, stack, want, target, ignored, yaw, pitch)) {
                            return new Job(target, support, side, hit, yaw, pitch, true);
                        }
                    }
                }
                if (side.getAxis().isVertical()) break;
            }
        }
        return null;
    }

    private static Vec3d faceHit(BlockPos b, Direction side, double off) {
        double x = b.getX() + 0.5 + side.getOffsetX() * 0.5;
        double y = b.getY() + 0.5 + side.getOffsetY() * 0.5;
        double z = b.getZ() + 0.5 + side.getOffsetZ() * 0.5;
        if (side.getAxis().isHorizontal()) y = b.getY() + off;
        return new Vec3d(x, y, z);
    }

    private static boolean matches(ClientWorld w, ClientPlayerEntity p, BlockHitResult hr, ItemStack stack, BlockState want,
                                   BlockPos target, Set<String> ignored, float yaw, float pitch) {
        float oldYaw = p.getYaw();
        float oldPitch = p.getPitch();
        p.setYaw(yaw);
        p.setPitch(pitch);
        try {
            ItemPlacementContext ctx = new ItemPlacementContext(p, Hand.MAIN_HAND, stack, hr);
            if (!ctx.canPlace()) return false;
            BlockState got = want.getBlock().getPlacementState(ctx);
            return got != null && got.canPlaceAt(w, target) && BlockClassifier.same(got, want, ignored);
        } finally {
            p.setYaw(oldYaw);
            p.setPitch(oldPitch);
        }
    }
}
