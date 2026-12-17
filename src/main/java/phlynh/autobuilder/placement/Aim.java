package phlynh.autobuilder.placement;

/** Minecraft yaw/pitch (degrees) for looking along a vector. yaw 0 = +Z, -90 = +X, pitch +90 = down. Pure Java. */
public final class Aim {
    private Aim() {}

    public static float[] yawPitch(double dx, double dy, double dz) {
        double h = Math.sqrt(dx * dx + dz * dz);
        float yaw = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
        float pitch = (float) -Math.toDegrees(Math.atan2(dy, h));
        return new float[]{yaw, pitch};
    }
}
