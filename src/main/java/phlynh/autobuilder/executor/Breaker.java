package phlynh.autobuilder.executor;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;

public final class Breaker {
    public enum Result { IDLE, BUSY, DONE, FAILED }

    private BlockPos target;
    private int ticks;
    private boolean autoTool;
    private int builderSlot;

    public boolean busy() {
        return target != null;
    }

    public void start(BlockPos pos, boolean autoTool, int builderSlot) {
        this.target = pos;
        this.ticks = 0;
        this.autoTool = autoTool;
        this.builderSlot = builderSlot;
    }

    public void cancel(MinecraftClient mc) {
        if (target != null && mc.interactionManager != null) mc.interactionManager.cancelBlockBreaking();
        target = null;
    }

    public Result tick(MinecraftClient mc, double reach) {
        if (target == null) return Result.IDLE;
        ClientPlayerEntity p = mc.player;
        ClientWorld w = mc.world;
        if (p == null || w == null || mc.interactionManager == null) {
            target = null;
            return Result.FAILED;
        }
        if (w.getBlockState(target).isAir()) {
            cancel(mc);
            return Result.DONE;
        }
        Vec3d eye = Geo.eye(p);
        Vec3d c = Vec3d.ofCenter(target);
        if (eye.squaredDistanceTo(c) > reach * reach || ++ticks > 300) {
            cancel(mc);
            return Result.FAILED;
        }
        if (ticks == 1 && autoTool) Stacks.equipBestTool(mc, p, w.getBlockState(target), builderSlot);
        Direction side = Direction.getFacing(eye.x - c.x, eye.y - c.y, eye.z - c.z);
        mc.interactionManager.updateBlockBreakingProgress(target, side);
        return Result.BUSY;
    }
}
