package me.skaffy.client.rt;

/**
 * Orthonormal basis built around an arbitrary unit normal, using the robust
 * Duff et al. ("Building an Orthonormal Basis, Revisited") construction.
 *
 * <p>Instances are mutable set/sample scratch objects; they are owned by a
 * single render thread and must not be shared between threads.</p>
 */
final class Onb {

    private double nx;
    private double ny;
    private double nz;
    private double ux;
    private double uy;
    private double uz;
    private double vx;
    private double vy;
    private double vz;

    /** Builds a basis whose W axis is {@code n}. */
    Onb set(Vec3 n) {
        nx = n.x();
        ny = n.y();
        nz = n.z();
        double sign = nz >= 0.0 ? 1.0 : -1.0;
        double a = -1.0 / (sign + nz);
        double b = nx * ny * a;
        ux = 1.0 + sign * nx * nx * a;
        uy = sign * b;
        uz = -sign * nx;
        vx = b;
        vy = sign + ny * ny * a;
        vz = -ny;
        return this;
    }

    /** Transforms a direction from the local (tangent, bitangent, normal) frame to world space. */
    Vec3 toWorld(double x, double y, double z) {
        return new Vec3(
                ux * x + vx * y + nx * z,
                uy * x + vy * y + ny * z,
                uz * x + vz * y + nz * z);
    }

    /** Transforms a world space direction into the local (tangent, bitangent, normal) frame. */
    Vec3 toLocal(Vec3 w) {
        return new Vec3(
                ux * w.x() + uy * w.y() + uz * w.z(),
                vx * w.x() + vy * w.y() + vz * w.z(),
                nx * w.x() + ny * w.y() + nz * w.z());
    }
}
