package me.skaffy.client.rt;

/**
 * Simple pinhole perspective camera.
 *
 * <p>The camera is immutable and thread safe; render threads only call
 * {@link #primaryRay(double, double, double, Ray)} which writes into a ray owned
 * by the caller.</p>
 */
public final class Camera {

    private final Vec3 origin;
    private final Vec3 forward;
    private final Vec3 right;
    private final Vec3 up;
    private final double tanHalfFovY;

    /**
     * Creates a camera looking from {@code (x, y, z)} at {@code (tx, ty, tz)}.
     *
     * <p>The supplied up vector is normalised and made perpendicular to the
     * view direction.</p>
     *
     * @param x camera position
     * @param y camera position
     * @param z camera position
     * @param tx look-at target
     * @param ty look-at target
     * @param tz look-at target
     * @param upX up hint
     * @param upY up hint
     * @param upZ up hint
     * @param fovYDegrees vertical field of view, clamped to {@code [1, 179]}
     */
    public Camera(double x, double y, double z,
                  double tx, double ty, double tz,
                  double upX, double upY, double upZ,
                  double fovYDegrees) {
        this.origin = new Vec3(x, y, z);

        Vec3 f = new Vec3(tx - x, ty - y, tz - z);
        if (f.lengthSquared() <= 1.0e-18) {
            f = new Vec3(0.0, 0.0, -1.0);
        }
        this.forward = f.normalized();

        Vec3 upHint = new Vec3(upX, upY, upZ);
        if (upHint.lengthSquared() <= 1.0e-18) {
            upHint = Vec3.UP;
        }
        Vec3 r = forward.cross(upHint);
        if (r.lengthSquared() <= 1.0e-18) {
            // Up hint is parallel to the view direction: pick any stable fallback.
            Vec3 fallback = Math.abs(forward.y()) < 0.99 ? Vec3.UP : new Vec3(1.0, 0.0, 0.0);
            r = forward.cross(fallback);
        }
        this.right = r.normalized();
        this.up = right.cross(forward).normalized();

        double fov = Math.max(1.0, Math.min(179.0, fovYDegrees));
        this.tanHalfFovY = Math.tan(Math.toRadians(fov) * 0.5);
    }

    /** Camera position. */
    public Vec3 origin() {
        return origin;
    }

    /** Normalised view direction. */
    public Vec3 forward() {
        return forward;
    }

    /**
     * Generates a primary ray through a pixel position.
     *
     * @param u horizontal pixel coordinate in {@code [0, 1)}, increasing to the
     *          right
     * @param v vertical pixel coordinate in {@code [0, 1)}, increasing downwards
     * @param aspect image aspect ratio ({@code width / height})
     * @param out ray to overwrite
     */
    public void primaryRay(double u, double v, double aspect, Ray out) {
        double sx = (2.0 * u - 1.0) * aspect * tanHalfFovY;
        double sy = (1.0 - 2.0 * v) * tanHalfFovY;
        double dx = forward.x() + right.x() * sx + up.x() * sy;
        double dy = forward.y() + right.y() * sx + up.y() * sy;
        double dz = forward.z() + right.z() * sx + up.z() * sy;
        out.set(origin.x(), origin.y(), origin.z(), dx, dy, dz);
    }
}
