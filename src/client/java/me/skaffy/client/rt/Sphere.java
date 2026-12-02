package me.skaffy.client.rt;

/**
 * Analytic ray/sphere intersection.
 */
public final class Sphere implements Primitive {

    private final Vec3 center;
    private final double radius;
    private final Material material;

    /**
     * Creates a sphere.
     *
     * @param cx centre x
     * @param cy centre y
     * @param cz centre z
     * @param radius radius (must be positive)
     * @param material surface material
     */
    public Sphere(double cx, double cy, double cz, double radius, Material material) {
        if (radius <= 0.0) {
            throw new IllegalArgumentException("sphere radius must be positive: " + radius);
        }
        if (material == null) {
            throw new NullPointerException("material");
        }
        this.center = new Vec3(cx, cy, cz);
        this.radius = radius;
        this.material = material;
    }

    /** Sphere centre. */
    public Vec3 center() {
        return center;
    }

    /** Sphere radius. */
    public double radius() {
        return radius;
    }

    /** Surface material. */
    public Material material() {
        return material;
    }

    @Override
    public boolean intersect(Ray ray, double tMin, double tMax, Hit out) {
        double ox = ray.originX - center.x();
        double oy = ray.originY - center.y();
        double oz = ray.originZ - center.z();
        double dx = ray.dirX;
        double dy = ray.dirY;
        double dz = ray.dirZ;

        double a = dx * dx + dy * dy + dz * dz;
        if (a <= 0.0) {
            return false;
        }
        double b = 2.0 * (ox * dx + oy * dy + oz * dz);
        double c = ox * ox + oy * oy + oz * oz - radius * radius;
        double disc = b * b - 4.0 * a * c;
        if (disc <= 0.0) {
            return false;
        }
        double root = Math.sqrt(disc);
        double inv2a = 1.0 / (2.0 * a);
        double t = (-b - root) * inv2a;
        if (t < tMin || t > tMax) {
            t = (-b + root) * inv2a;
            if (t < tMin || t > tMax) {
                return false;
            }
        }

        double px = ray.originX + dx * t;
        double py = ray.originY + dy * t;
        double pz = ray.originZ + dz * t;

        double nx = (px - center.x()) / radius;
        double ny = (py - center.y()) / radius;
        double nz = (pz - center.z()) / radius;
        boolean backFace = dx * nx + dy * ny + dz * nz > 0.0;
        if (backFace) {
            nx = -nx;
            ny = -ny;
            nz = -nz;
        }
        out.set(t, px, py, pz, nx, ny, nz, backFace, material);
        return true;
    }
}
