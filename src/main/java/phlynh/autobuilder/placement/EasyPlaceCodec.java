package phlynh.autobuilder.placement;

import net.minecraft.block.BlockState;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;

public interface EasyPlaceCodec {
    /** Returns the hit vector that carries the state in the Accurate Block Placement encoding. */
    Vec3d encode(BlockState target, BlockPos pos, Direction side, Vec3d hit);

    /**
     * UNKNOWN: no verified bit layout of the Litematica/Servux protocol was provided, so no codec exists.
     * null means "use the vanilla placement solver". Fill in per protocol version once the layout is confirmed.
     */
    static EasyPlaceCodec forVersion(int version) {
        return null;
    }
}
