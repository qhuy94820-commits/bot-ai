package phlynh.autobuilder.executor;

import net.minecraft.entity.Entity;
import net.minecraft.util.math.Vec3d;

public final class Geo {
    private Geo() {}

    public static Vec3d pos(Entity e) {
        return new Vec3d(e.getX(), e.getY(), e.getZ());
    }

    public static Vec3d eye(Entity e) {
        return new Vec3d(e.getX(), e.getEyeY(), e.getZ());
    }
}
