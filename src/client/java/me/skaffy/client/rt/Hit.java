package me.skaffy.client.rt;

/**
 * Mutable intersection result, reused by every {@link Primitive} during
 * traversal to avoid allocating per ray.
 *
 * <p>The stored normal is a geometric unit normal that has already been
 * oriented to face the incident ray. {@link #backFace} records whether the
 * original surface normal pointed the other way, which is what the path tracer
 * uses to tell entering a dielectric from leaving it.</p>
 */
public final class Hit {

    /** Distance along the ray. */
    public double t;
    /** Hit position. */
    public double x;
    public double y;
    public double z;
    /** Geometric unit normal, oriented to face the incident ray. */
    public double nx;
    public double ny;
    public double nz;
    /** Material of the hit primitive. */
    public Material material;
    /** True when the ray hit the primitive from behind its geometric normal. */
    public boolean backFace;

    /** Creates an empty hit (t = +infinity, no material). */
    public Hit() {
        clear();
    }

    /** Resets this hit to "no intersection". */
    public void clear() {
        t = Double.POSITIVE_INFINITY;
        x = 0.0;
        y = 0.0;
        z = 0.0;
        nx = 0.0;
        ny = 0.0;
        nz = 0.0;
        material = null;
        backFace = false;
    }

    /**
     * Fills this hit.
     *
     * @param t distance along the ray
     * @param x hit position
     * @param y hit position
     * @param z hit position
     * @param nx geometric normal facing the ray
     * @param ny geometric normal facing the ray
     * @param nz geometric normal facing the ray
     * @param material material of the primitive
     */
    public void set(double t, double x, double y, double z,
                    double nx, double ny, double nz, Material material) {
        set(t, x, y, z, nx, ny, nz, false, material);
    }

    /**
     * Fills this hit including the back-face flag.
     *
     * @param t distance along the ray
     * @param x hit position
     * @param y hit position
     * @param z hit position
     * @param nx geometric normal facing the ray
     * @param ny geometric normal facing the ray
     * @param nz geometric normal facing the ray
     * @param backFace true when the surface was hit from behind
     * @param material material of the primitive
     */
    public void set(double t, double x, double y, double z,
                    double nx, double ny, double nz, boolean backFace, Material material) {
        this.t = t;
        this.x = x;
        this.y = y;
        this.z = z;
        this.nx = nx;
        this.ny = ny;
        this.nz = nz;
        this.backFace = backFace;
        this.material = material;
    }

    /** Hit position as a vector. */
    public Vec3 point() {
        return new Vec3(x, y, z);
    }

    /** Surface normal as a vector. */
    public Vec3 normal() {
        return new Vec3(nx, ny, nz);
    }
}
