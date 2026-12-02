package me.skaffy.client.rt;

/**
 * Double sided triangle primitive intersected with the M&ouml;ller-Trumbore
 * algorithm.
 *
 * <p>Both sides of the triangle are shaded: the reported normal is flipped so
 * that it always faces the incident ray, while the {@link Hit#backFace} flag
 * remembers the original orientation.</p>
 */
public final class Triangle implements Primitive {

    private final Vec3 a;
    private final Vec3 b;
    private final Vec3 c;
    private final Vec3 edge1;
    private final Vec3 edge2;
    private final Material material;

    /**
     * Creates a triangle.
     *
     * @param ax first vertex x
     * @param ay first vertex y
     * @param az first vertex z
     * @param bx second vertex x
     * @param by second vertex y
     * @param bz second vertex z
     * @param cx third vertex x
     * @param cy third vertex y
     * @param cz third vertex z
     * @param material surface material
     */
    public Triangle(double ax, double ay, double az,
                    double bx, double by, double bz,
                    double cx, double cy, double cz,
                    Material material) {
        if (material == null) {
            throw new NullPointerException("material");
        }
        this.a = new Vec3(ax, ay, az);
        this.b = new Vec3(bx, by, bz);
        this.c = new Vec3(cx, cy, cz);
        this.edge1 = this.b.sub(this.a);
        this.edge2 = this.c.sub(this.a);
        this.material = material;
    }

    /** First vertex. */
    public Vec3 a() {
        return a;
    }

    /** Second vertex. */
    public Vec3 b() {
        return b;
    }

    /** Third vertex. */
    public Vec3 c() {
        return c;
    }

    /** Surface material. */
    public Material material() {
        return material;
    }

    /** Area weighted normal (edge1 x edge2), not normalised. */
    public Vec3 unnormalisedNormal() {
        return edge1.cross(edge2);
    }

    /** Bounding box minimum corner. */
    public Vec3 boundsMin() {
        return new Vec3(Math.min(a.x(), Math.min(b.x(), c.x())),
                Math.min(a.y(), Math.min(b.y(), c.y())),
                Math.min(a.z(), Math.min(b.z(), c.z())));
    }

    /** Bounding box maximum corner. */
    public Vec3 boundsMax() {
        return new Vec3(Math.max(a.x(), Math.max(b.x(), c.x())),
                Math.max(a.y(), Math.max(b.y(), c.y())),
                Math.max(a.z(), Math.max(b.z(), c.z())));
    }

    /** Vertex centroid, used for BVH splitting. */
    public Vec3 centroid() {
        return new Vec3((a.x() + b.x() + c.x()) / 3.0,
                (a.y() + b.y() + c.y()) / 3.0,
                (a.z() + b.z() + c.z()) / 3.0);
    }

    @Override
    public boolean intersect(Ray ray, double tMin, double tMax, Hit out) {
        // pvec = dir x edge2
        double px = ray.dirY * edge2.z() - ray.dirZ * edge2.y();
        double py = ray.dirZ * edge2.x() - ray.dirX * edge2.z();
        double pz = ray.dirX * edge2.y() - ray.dirY * edge2.x();

        double det = edge1.x() * px + edge1.y() * py + edge1.z() * pz;
        if (Math.abs(det) < 1.0e-12) {
            return false;
        }
        double invDet = 1.0 / det;

        double sx = ray.originX - a.x();
        double sy = ray.originY - a.y();
        double sz = ray.originZ - a.z();

        double u = (sx * px + sy * py + sz * pz) * invDet;
        if (u < 0.0 || u > 1.0) {
            return false;
        }

        // qvec = tvec x edge1
        double qx = sy * edge1.z() - sz * edge1.y();
        double qy = sz * edge1.x() - sx * edge1.z();
        double qz = sx * edge1.y() - sy * edge1.x();

        double v = (ray.dirX * qx + ray.dirY * qy + ray.dirZ * qz) * invDet;
        if (v < 0.0 || u + v > 1.0) {
            return false;
        }

        double t = (edge2.x() * qx + edge2.y() * qy + edge2.z() * qz) * invDet;
        if (t < tMin || t > tMax) {
            return false;
        }

        double nx = edge1.y() * edge2.z() - edge1.z() * edge2.y();
        double ny = edge1.z() * edge2.x() - edge1.x() * edge2.z();
        double nz = edge1.x() * edge2.y() - edge1.y() * edge2.x();
        double len = Math.sqrt(nx * nx + ny * ny + nz * nz);
        if (len < 1.0e-18) {
            return false;
        }
        double invLen = 1.0 / len;
        nx *= invLen;
        ny *= invLen;
        nz *= invLen;

        boolean backFace = ray.dirX * nx + ray.dirY * ny + ray.dirZ * nz > 0.0;
        if (backFace) {
            nx = -nx;
            ny = -ny;
            nz = -nz;
        }

        out.set(t,
                ray.originX + ray.dirX * t,
                ray.originY + ray.dirY * t,
                ray.originZ + ray.dirZ * t,
                nx, ny, nz, backFace, material);
        return true;
    }
}
