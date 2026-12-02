package me.skaffy.client.rt;

/**
 * Mutable ray (origin plus a normalised direction).
 *
 * <p>Rays are mutable and are commonly reused between samples in order to keep
 * the render loop allocation free. The direction is always normalised by
 * {@link #set(double, double, double, double, double, double)}.</p>
 */
public final class Ray {

    /** Origin of the ray. */
    public double originX;
    public double originY;
    public double originZ;
    /** Unit length direction of the ray. */
    public double dirX;
    public double dirY;
    public double dirZ;

    /** Creates a ray pointing down the -Z axis, positioned at the origin. */
    public Ray() {
        this(0.0, 0.0, 0.0, 0.0, 0.0, -1.0);
    }

    /**
     * Creates a ray.
     *
     * @param ox origin x
     * @param oy origin y
     * @param oz origin z
     * @param dx direction x (normalised by this constructor)
     * @param dy direction y (normalised by this constructor)
     * @param dz direction z (normalised by this constructor)
     */
    public Ray(double ox, double oy, double oz, double dx, double dy, double dz) {
        set(ox, oy, oz, dx, dy, dz);
    }

    /** Creates a ray from two vectors. */
    public Ray(Vec3 origin, Vec3 direction) {
        set(origin.x(), origin.y(), origin.z(), direction.x(), direction.y(), direction.z());
    }

    /**
     * Re-initialises this ray.
     *
     * @return {@code this}, for chaining
     */
    public Ray set(double ox, double oy, double oz, double dx, double dy, double dz) {
        originX = ox;
        originY = oy;
        originZ = oz;
        double len = Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (len <= 1.0e-300) {
            dirX = 0.0;
            dirY = 0.0;
            dirZ = -1.0;
        } else {
            double inv = 1.0 / len;
            dirX = dx * inv;
            dirY = dy * inv;
            dirZ = dz * inv;
        }
        return this;
    }

    /** Re-initialises this ray from two vectors. */
    public Ray set(Vec3 origin, Vec3 direction) {
        return set(origin.x(), origin.y(), origin.z(), direction.x(), direction.y(), direction.z());
    }

    /** Copies origin and direction from another ray. */
    public Ray set(Ray other) {
        originX = other.originX;
        originY = other.originY;
        originZ = other.originZ;
        dirX = other.dirX;
        dirY = other.dirY;
        dirZ = other.dirZ;
        return this;
    }

    /** Returns an independent copy of this ray. */
    public Ray copy() {
        return new Ray(originX, originY, originZ, dirX, dirY, dirZ);
    }

    /** Ray origin as a vector. */
    public Vec3 origin() {
        return new Vec3(originX, originY, originZ);
    }

    /** Unit direction as a vector. */
    public Vec3 direction() {
        return new Vec3(dirX, dirY, dirZ);
    }

    /** Point along the ray at parameter {@code t}. */
    public Vec3 pointAt(double t) {
        return new Vec3(originX + dirX * t, originY + dirY * t, originZ + dirZ * t);
    }
}
