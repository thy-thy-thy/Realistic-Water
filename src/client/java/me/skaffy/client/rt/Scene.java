package me.skaffy.client.rt;

import java.util.ArrayList;
import java.util.List;

/**
 * A renderable scene: a list of analytic spheres plus triangle geometry
 * accelerated by a median-split BVH, together with a procedural sky and a sun
 * (directional disk light).
 *
 * <p>Build once with {@link #build()}, then the scene is immutable and may be
 * traversed concurrently by any number of render threads. Adding geometry after
 * {@code build()} throws {@link IllegalStateException}.</p>
 *
 * <p>All colours are linear RGB radiance values.</p>
 */
public final class Scene {

    /** Default angular radius of the sun disk in degrees. */
    public static final double DEFAULT_SUN_ANGULAR_RADIUS_DEGREES = 1.0;

    private static final int BVH_LEAF_SIZE = 4;
    private static final double INFINITY = Double.POSITIVE_INFINITY;
    private static final int MAX_BVH_DEPTH = 64;
    private static final ThreadLocal<int[]> TRAVERSAL_STACK =
            ThreadLocal.withInitial(() -> new int[2 * MAX_BVH_DEPTH + 4]);

    private final List<Sphere> sphereList = new ArrayList<>();
    private final List<Triangle> triangleList = new ArrayList<>();

    private Sphere[] spheres = new Sphere[0];
    private Triangle[] triangles = new Triangle[0];
    private int[] triangleOrder = new int[0];

    private double[] nodeBounds = new double[0];
    private int[] nodeLeft = new int[0];
    private int[] nodeRight = new int[0];
    private int[] nodeStart = new int[0];
    private int[] nodeCount = new int[0];
    private int nodeTotal = 0;

    private boolean built = false;

    private Vec3 skyZenith = new Vec3(0.20, 0.42, 0.85);
    private Vec3 skyHorizon = new Vec3(0.85, 0.90, 1.00);
    private Vec3 skyGround = new Vec3(0.10, 0.09, 0.08);

    private Vec3 sunDirection = new Vec3(0.0, 1.0, 0.0);
    private Vec3 sunColor = new Vec3(1.0, 1.0, 1.0);
    private double sunIntensity = 0.0;
    private double sunAngularRadius = Math.toRadians(DEFAULT_SUN_ANGULAR_RADIUS_DEGREES);
    private double sunCosRadius = Math.cos(sunAngularRadius);

    /** Creates an empty scene. */
    public Scene() {
    }

    // ------------------------------------------------------------------
    // Geometry construction
    // ------------------------------------------------------------------

    /**
     * Adds an analytic sphere.
     *
     * @param cx centre x
     * @param cy centre y
     * @param cz centre z
     * @param r radius
     * @param m material
     */
    public void addSphere(double cx, double cy, double cz, double r, Material m) {
        ensureNotBuilt();
        sphereList.add(new Sphere(cx, cy, cz, r, m));
    }

    /**
     * Adds a single double sided triangle.
     */
    public void addTriangle(double ax, double ay, double az,
                            double bx, double by, double bz,
                            double cx, double cy, double cz,
                            Material m) {
        ensureNotBuilt();
        triangleList.add(new Triangle(ax, ay, az, bx, by, bz, cx, cy, cz, m));
    }

    /**
     * Adds an axis aligned box as 12 triangles.
     *
     * @param minX minimum x
     * @param minY minimum y
     * @param minZ minimum z
     * @param maxX maximum x
     * @param maxY maximum y
     * @param maxZ maximum z
     * @param m material
     */
    public void addBox(double minX, double minY, double minZ,
                       double maxX, double maxY, double maxZ, Material m) {
        ensureNotBuilt();
        double x0 = Math.min(minX, maxX);
        double y0 = Math.min(minY, maxY);
        double z0 = Math.min(minZ, maxZ);
        double x1 = Math.max(minX, maxX);
        double y1 = Math.max(minY, maxY);
        double z1 = Math.max(minZ, maxZ);

        // Bottom (y0) and top (y1).
        addQuad(x0, y0, z0, x0, y0, z1, x1, y0, z1, x1, y0, z0, m);
        addQuad(x0, y1, z0, x1, y1, z0, x1, y1, z1, x0, y1, z1, m);
        // Front (z1) and back (z0).
        addQuad(x0, y0, z1, x1, y0, z1, x1, y1, z1, x0, y1, z1, m);
        addQuad(x1, y0, z0, x0, y0, z0, x0, y1, z0, x1, y1, z0, m);
        // Left (x0) and right (x1).
        addQuad(x0, y0, z0, x0, y0, z1, x0, y1, z1, x0, y1, z0, m);
        addQuad(x1, y0, z1, x1, y0, z0, x1, y1, z0, x1, y1, z1, m);
    }

    /**
     * Adds a flat triangle soup. The array must contain exactly nine doubles per
     * triangle ({@code ax, ay, az, bx, by, bz, cx, cy, cz}).
     *
     * <p>This is the entry point used for generated meshes such as cloth.</p>
     *
     * @param positions flat triangle list
     * @param m material shared by all triangles
     */
    public void addMesh(double[] positions, Material m) {
        ensureNotBuilt();
        if (positions == null) {
            throw new NullPointerException("positions");
        }
        if (positions.length % 9 != 0) {
            throw new IllegalArgumentException("positions length must be a multiple of 9, was " + positions.length);
        }
        for (int i = 0; i < positions.length; i += 9) {
            triangleList.add(new Triangle(
                    positions[i], positions[i + 1], positions[i + 2],
                    positions[i + 3], positions[i + 4], positions[i + 5],
                    positions[i + 6], positions[i + 7], positions[i + 8], m));
        }
    }

    private void addQuad(double ax, double ay, double az,
                         double bx, double by, double bz,
                         double cx, double cy, double cz,
                         double dx, double dy, double dz,
                         Material m) {
        addTriangle(ax, ay, az, bx, by, bz, cx, cy, cz, m);
        addTriangle(ax, ay, az, cx, cy, cz, dx, dy, dz, m);
    }

    // ------------------------------------------------------------------
    // Environment
    // ------------------------------------------------------------------

    /**
     * Sets the three colour stops of the procedural sky gradient.
     *
     * @param zenithR zenith red at the top of the sky
     * @param zenithG zenith green
     * @param zenithB zenith blue
     * @param horizonR horizon red
     * @param horizonG horizon green
     * @param horizonB horizon blue
     * @param groundR colour below the horizon (red)
     * @param groundG colour below the horizon (green)
     * @param groundB colour below the horizon (blue)
     */
    public void setSky(double zenithR, double zenithG, double zenithB,
                       double horizonR, double horizonG, double horizonB,
                       double groundR, double groundG, double groundB) {
        this.skyZenith = new Vec3(Math.max(0.0, zenithR), Math.max(0.0, zenithG), Math.max(0.0, zenithB));
        this.skyHorizon = new Vec3(Math.max(0.0, horizonR), Math.max(0.0, horizonG), Math.max(0.0, horizonB));
        this.skyGround = new Vec3(Math.max(0.0, groundR), Math.max(0.0, groundG), Math.max(0.0, groundB));
    }

    /**
     * Sets the sun (a directional disk light).
     *
     * @param dirX direction from the scene <b>towards</b> the sun (x)
     * @param dirY direction from the scene towards the sun (y)
     * @param dirZ direction from the scene towards the sun (z)
     * @param r linear sun colour red
     * @param g linear sun colour green
     * @param b linear sun colour blue
     * @param intensity radiance of the sun disk (large values, e.g. 2000-5000,
     *                  are appropriate: the radiance is multiplied by the tiny
     *                  solid angle of the disk during next-event estimation)
     */
    public void setSun(double dirX, double dirY, double dirZ,
                       double r, double g, double b, double intensity) {
        Vec3 dir = new Vec3(dirX, dirY, dirZ);
        if (dir.lengthSquared() <= 1.0e-18) {
            dir = Vec3.UP;
        }
        this.sunDirection = dir.normalized();
        this.sunColor = new Vec3(Math.max(0.0, r), Math.max(0.0, g), Math.max(0.0, b));
        this.sunIntensity = Math.max(0.0, intensity);
    }

    /**
     * Sets the angular radius of the sun disk (controls shadow softness and the
     * size of the visible sun). Defaults to
     * {@link #DEFAULT_SUN_ANGULAR_RADIUS_DEGREES}.
     *
     * @param degrees angular radius in degrees, clamped to {@code [0.02, 20]}
     */
    public void setSunAngularRadius(double degrees) {
        double clamped = Math.max(0.02, Math.min(20.0, degrees));
        this.sunAngularRadius = Math.toRadians(clamped);
        this.sunCosRadius = Math.cos(this.sunAngularRadius);
    }

    /** Direction from the scene towards the sun (unit length). */
    public Vec3 sunDirection() {
        return sunDirection;
    }

    /** Linear colour of the sun. */
    public Vec3 sunColor() {
        return sunColor;
    }

    /** Radiance of the sun disk. */
    public double sunIntensity() {
        return sunIntensity;
    }

    /** True when a sun has been configured with a positive intensity. */
    public boolean hasSun() {
        return sunIntensity > 0.0;
    }

    /** Angular radius of the sun in radians. */
    public double sunAngularRadius() {
        return sunAngularRadius;
    }

    /** Solid angle covered by the sun disk. */
    public double sunSolidAngle() {
        return 2.0 * Math.PI * (1.0 - sunCosRadius);
    }

    /** Radiance of the sun disk (colour times intensity). */
    public Vec3 sunRadiance() {
        return sunColor.mul(sunIntensity);
    }

    /**
     * Gradient sky radiance for a direction (does not include the sun disk).
     *
     * @param direction unit view direction
     * @return linear radiance
     */
    public Vec3 skyRadiance(Vec3 direction) {
        double y = Math.max(-1.0, Math.min(1.0, direction.y()));
        if (y >= 0.0) {
            double t = Math.pow(y, 0.5);
            return skyHorizon.lerp(skyZenith, t);
        }
        double t = Math.pow(-y, 0.5);
        return skyHorizon.lerp(skyGround, t);
    }

    /**
     * Radiance of the sun disk when looking along {@code direction}, with a
     * small soft edge for antialiasing.
     *
     * @param direction unit view direction
     * @return linear radiance of the disk, or zero when the direction misses it
     */
    public Vec3 sunDiskRadiance(Vec3 direction) {
        if (sunIntensity <= 0.0) {
            return Vec3.ZERO;
        }
        double cosAngle = direction.dot(sunDirection);
        double edge = 2.0e-5;
        double t = (cosAngle - (sunCosRadius - edge)) / edge;
        if (t <= 0.0) {
            return Vec3.ZERO;
        }
        double w = Math.min(1.0, t);
        w = w * w * (3.0 - 2.0 * w);
        return sunColor.mul(sunIntensity * w);
    }

    /**
     * Uniformly samples a direction inside the sun disk, for next-event
     * estimation.
     *
     * @param u1 uniform random number in {@code [0, 1)}
     * @param u2 uniform random number in {@code [0, 1)}
     * @return unit direction towards a point on the sun disk
     */
    public Vec3 sampleSunDirection(double u1, double u2) {
        double cosTheta = 1.0 - u1 * (1.0 - sunCosRadius);
        double sinTheta = Math.sqrt(Math.max(0.0, 1.0 - cosTheta * cosTheta));
        double phi = 2.0 * Math.PI * u2;
        Onb onb = new Onb().set(sunDirection);
        return onb.toWorld(sinTheta * Math.cos(phi), sinTheta * Math.sin(phi), cosTheta);
    }

    // ------------------------------------------------------------------
    // Build / queries
    // ------------------------------------------------------------------

    /** Number of analytic spheres in this scene. */
    public int sphereCount() {
        return built ? spheres.length : sphereList.size();
    }

    /** Number of triangles in this scene. */
    public int triangleCount() {
        return built ? triangles.length : triangleList.size();
    }

    /** True once {@link #build()} has been called. */
    public boolean isBuilt() {
        return built;
    }

    /**
     * Freezes the scene, snapshots the primitive lists and builds the triangle
     * BVH. Must be called before rendering. Calling it again rebuilds the BVH
     * from the current primitive lists.
     */
    public void build() {
        spheres = sphereList.toArray(new Sphere[0]);
        triangles = triangleList.toArray(new Triangle[0]);
        int n = triangles.length;

        if (n == 0) {
            triangleOrder = new int[0];
            nodeBounds = new double[0];
            nodeLeft = new int[0];
            nodeRight = new int[0];
            nodeStart = new int[0];
            nodeCount = new int[0];
            nodeTotal = 0;
            built = true;
            return;
        }

        double[] centroids = new double[n * 3];
        for (int i = 0; i < n; i++) {
            Vec3 centroid = triangles[i].centroid();
            centroids[i * 3] = centroid.x();
            centroids[i * 3 + 1] = centroid.y();
            centroids[i * 3 + 2] = centroid.z();
        }
        int[] order = new int[n];
        for (int i = 0; i < n; i++) {
            order[i] = i;
        }

        int nodeCapacity = 2 * n;
        nodeBounds = new double[nodeCapacity * 6];
        nodeLeft = new int[nodeCapacity];
        nodeRight = new int[nodeCapacity];
        nodeStart = new int[nodeCapacity];
        nodeCount = new int[nodeCapacity];
        nodeTotal = 0;

        buildNode(order, 0, n, centroids);

        triangleOrder = order;
        built = true;
    }

    private int buildNode(int[] order, int start, int end, double[] centroids) {
        int node = nodeTotal++;
        int base = node * 6;

        double minX = INFINITY;
        double minY = INFINITY;
        double minZ = INFINITY;
        double maxX = -INFINITY;
        double maxY = -INFINITY;
        double maxZ = -INFINITY;
        for (int i = start; i < end; i++) {
            Triangle tri = triangles[order[i]];
            Vec3 lo = tri.boundsMin();
            Vec3 hi = tri.boundsMax();
            if (lo.x() < minX) {
                minX = lo.x();
            }
            if (lo.y() < minY) {
                minY = lo.y();
            }
            if (lo.z() < minZ) {
                minZ = lo.z();
            }
            if (hi.x() > maxX) {
                maxX = hi.x();
            }
            if (hi.y() > maxY) {
                maxY = hi.y();
            }
            if (hi.z() > maxZ) {
                maxZ = hi.z();
            }
        }
        nodeBounds[base] = minX;
        nodeBounds[base + 1] = minY;
        nodeBounds[base + 2] = minZ;
        nodeBounds[base + 3] = maxX;
        nodeBounds[base + 4] = maxY;
        nodeBounds[base + 5] = maxZ;

        int count = end - start;
        if (count <= BVH_LEAF_SIZE) {
            nodeLeft[node] = -1;
            nodeRight[node] = -1;
            nodeStart[node] = start;
            nodeCount[node] = count;
            return node;
        }

        // Split at the median centroid along the axis with the largest spread.
        double cminX = INFINITY;
        double cminY = INFINITY;
        double cminZ = INFINITY;
        double cmaxX = -INFINITY;
        double cmaxY = -INFINITY;
        double cmaxZ = -INFINITY;
        for (int i = start; i < end; i++) {
            int id = order[i] * 3;
            double cx = centroids[id];
            double cy = centroids[id + 1];
            double cz = centroids[id + 2];
            if (cx < cminX) {
                cminX = cx;
            }
            if (cy < cminY) {
                cminY = cy;
            }
            if (cz < cminZ) {
                cminZ = cz;
            }
            if (cx > cmaxX) {
                cmaxX = cx;
            }
            if (cy > cmaxY) {
                cmaxY = cy;
            }
            if (cz > cmaxZ) {
                cmaxZ = cz;
            }
        }
        double ex = cmaxX - cminX;
        double ey = cmaxY - cminY;
        double ez = cmaxZ - cminZ;
        int axis = 0;
        double extent = ex;
        if (ey > extent) {
            axis = 1;
            extent = ey;
        }
        if (ez > extent) {
            axis = 2;
            extent = ez;
        }
        if (extent <= 1.0e-12) {
            // Degenerate cluster: cannot split along any axis.
            nodeLeft[node] = -1;
            nodeRight[node] = -1;
            nodeStart[node] = start;
            nodeCount[node] = count;
            return node;
        }

        sortRange(order, start, end, centroids, axis);
        int mid = (start + end) >>> 1;
        if (mid <= start || mid >= end) {
            nodeLeft[node] = -1;
            nodeRight[node] = -1;
            nodeStart[node] = start;
            nodeCount[node] = count;
            return node;
        }
        int left = buildNode(order, start, mid, centroids);
        int right = buildNode(order, mid, end, centroids);
        nodeLeft[node] = left;
        nodeRight[node] = right;
        nodeStart[node] = -1;
        nodeCount[node] = 0;
        return node;
    }

    /**
     * In-place median sort of a triangle index range by the centroid component,
     * implemented as a deterministic quicksort (no allocation, no random
     * pivots). Only used while building.
     */
    private static void sortRange(int[] order, int start, int end, double[] centroids, int axis) {
        quickSort(order, start, end - 1, centroids, axis);
    }

    private static void quickSort(int[] order, int lo, int hi, double[] centroids, int axis) {
        while (lo < hi) {
            if (hi - lo < 12) {
                insertionSort(order, lo, hi, centroids, axis);
                return;
            }
            int mid = (lo + hi) >>> 1;
            double pivot = medianOfThree(
                    centroids[order[lo] * 3 + axis],
                    centroids[order[mid] * 3 + axis],
                    centroids[order[hi] * 3 + axis]);
            int i = lo;
            int j = hi;
            while (i <= j) {
                while (centroids[order[i] * 3 + axis] < pivot) {
                    i++;
                }
                while (centroids[order[j] * 3 + axis] > pivot) {
                    j--;
                }
                if (i <= j) {
                    int tmp = order[i];
                    order[i] = order[j];
                    order[j] = tmp;
                    i++;
                    j--;
                }
            }
            if (j - lo < hi - i) {
                quickSort(order, lo, j, centroids, axis);
                lo = i;
            } else {
                quickSort(order, i, hi, centroids, axis);
                hi = j;
            }
        }
    }

    private static void insertionSort(int[] order, int lo, int hi, double[] centroids, int axis) {
        for (int i = lo + 1; i <= hi; i++) {
            int value = order[i];
            double key = centroids[value * 3 + axis];
            int j = i - 1;
            while (j >= lo && centroids[order[j] * 3 + axis] > key) {
                order[j + 1] = order[j];
                j--;
            }
            order[j + 1] = value;
        }
    }

    private static double medianOfThree(double a, double b, double c) {
        if (a < b) {
            if (b < c) {
                return b;
            }
            return a < c ? c : a;
        }
        if (a < c) {
            return a;
        }
        return b < c ? c : b;
    }

    // ------------------------------------------------------------------
    // Ray queries (safe for concurrent readers)
    // ------------------------------------------------------------------

    /**
     * Finds the closest intersection in {@code [tMin, tMax]}.
     *
     * @param ray the ray
     * @param tMin minimum accepted distance
     * @param tMax maximum accepted distance
     * @param out hit record to fill; its previous contents are ignored
     * @return {@code true} when something was hit
     */
    public boolean intersect(Ray ray, double tMin, double tMax, Hit out) {
        double best = tMax;
        boolean any = false;

        if (nodeTotal > 0) {
            int[] stack = TRAVERSAL_STACK.get();
            int sp = 0;
            stack[sp++] = 0;
            double invX = 1.0 / ray.dirX;
            double invY = 1.0 / ray.dirY;
            double invZ = 1.0 / ray.dirZ;

            while (sp > 0) {
                int node = stack[--sp];
                if (!nodeHit(node, ray, invX, invY, invZ, tMin, best)) {
                    continue;
                }
                int left = nodeLeft[node];
                if (left < 0) {
                    int start = nodeStart[node];
                    int end = start + nodeCount[node];
                    for (int i = start; i < end; i++) {
                        Triangle tri = triangles[triangleOrder[i]];
                        if (tri.intersect(ray, tMin, best, out)) {
                            best = out.t;
                            any = true;
                        }
                    }
                } else {
                    stack[sp++] = left;
                    stack[sp++] = nodeRight[node];
                }
            }
        }

        for (Sphere sphere : spheres) {
            if (sphere.intersect(ray, tMin, best, out)) {
                best = out.t;
                any = true;
            }
        }
        return any;
    }

    /**
     * Shadow ray / any-hit query with an externally supplied scratch hit record
     * (useful to keep hot render loops allocation free).
     *
     * @return {@code true} when anything blocks the ray within {@code [tMin, tMax]}
     */
    public boolean occluded(Ray ray, double tMin, double tMax, Hit scratch) {
        if (nodeTotal > 0) {
            int[] stack = TRAVERSAL_STACK.get();
            int sp = 0;
            stack[sp++] = 0;
            double invX = 1.0 / ray.dirX;
            double invY = 1.0 / ray.dirY;
            double invZ = 1.0 / ray.dirZ;

            while (sp > 0) {
                int node = stack[--sp];
                if (!nodeHit(node, ray, invX, invY, invZ, tMin, tMax)) {
                    continue;
                }
                int left = nodeLeft[node];
                if (left < 0) {
                    int start = nodeStart[node];
                    int end = start + nodeCount[node];
                    for (int i = start; i < end; i++) {
                        if (triangles[triangleOrder[i]].intersect(ray, tMin, tMax, scratch)) {
                            return true;
                        }
                    }
                } else {
                    stack[sp++] = left;
                    stack[sp++] = nodeRight[node];
                }
            }
        }
        for (Sphere sphere : spheres) {
            if (sphere.intersect(ray, tMin, tMax, scratch)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Shadow ray / any-hit query. Allocates a scratch hit record; prefer the
     * overload taking a scratch record in hot loops.
     */
    public boolean occluded(Ray ray, double tMin, double tMax) {
        return occluded(ray, tMin, tMax, new Hit());
    }

    /** Slab test against a BVH node's AABB. */
    private boolean nodeHit(int node, Ray ray, double invX, double invY, double invZ,
                            double tMin, double tMax) {
        int base = node * 6;
        double t0 = tMin;
        double t1 = tMax;

        double a0 = (nodeBounds[base] - ray.originX) * invX;
        double a1 = (nodeBounds[base + 3] - ray.originX) * invX;
        if (a0 == a0 && a1 == a1) {
            if (a0 > a1) {
                double tmp = a0;
                a0 = a1;
                a1 = tmp;
            }
            if (a0 > t0) {
                t0 = a0;
            }
            if (a1 < t1) {
                t1 = a1;
            }
            if (t0 > t1) {
                return false;
            }
        }

        a0 = (nodeBounds[base + 1] - ray.originY) * invY;
        a1 = (nodeBounds[base + 4] - ray.originY) * invY;
        if (a0 == a0 && a1 == a1) {
            if (a0 > a1) {
                double tmp = a0;
                a0 = a1;
                a1 = tmp;
            }
            if (a0 > t0) {
                t0 = a0;
            }
            if (a1 < t1) {
                t1 = a1;
            }
            if (t0 > t1) {
                return false;
            }
        }

        a0 = (nodeBounds[base + 2] - ray.originZ) * invZ;
        a1 = (nodeBounds[base + 5] - ray.originZ) * invZ;
        if (a0 == a0 && a1 == a1) {
            if (a0 > a1) {
                double tmp = a0;
                a0 = a1;
                a1 = tmp;
            }
            if (a0 > t0) {
                t0 = a0;
            }
            if (a1 < t1) {
                t1 = a1;
            }
            if (t0 > t1) {
                return false;
            }
        }
        return true;
    }

    private void ensureNotBuilt() {
        if (built) {
            throw new IllegalStateException("scene has already been built; create a new Scene to add more geometry");
        }
    }

    // ------------------------------------------------------------------
    // Demo scene
    // ------------------------------------------------------------------

    /**
     * Builds and returns a small "showcase" scene used for smoke tests: a large
     * diffuse ground plane, a red diffuse sphere, a metal sphere, a glass
     * sphere, and a low transmissive water pool, lit by a gradient sky and a
     * sun.
     *
     * <p>The returned scene is already built and ready to render.</p>
     *
     * @return the built demo scene
     */
    public static Scene demo() {
        Scene scene = new Scene();
        scene.setSky(0.10, 0.28, 0.66,   // zenith
                0.60, 0.66, 0.76,       // horizon
                0.07, 0.065, 0.06);     // below horizon
        scene.setSun(0.35, 0.62, 0.70, 1.00, 0.96, 0.88, 2600.0);

        // Ground.
        scene.addBox(-200.0, -1.0, -200.0, 200.0, 0.0, 200.0,
                Material.diffuse(0.42, 0.40, 0.37));

        // Three spheres: diffuse, metal and glass.
        scene.addSphere(-2.6, 1.0, -0.2, 1.0, Material.diffuse(0.80, 0.16, 0.11));
        scene.addSphere(0.0, 1.0, -0.6, 1.0, Material.metal(0.95, 0.93, 0.89, 0.18));
        scene.addSphere(2.6, 1.0, 0.1, 1.0, Material.glass(0.92, 0.96, 1.00, 1.5));

        // Low, transmissive water slab in front of the spheres.
        scene.addBox(-3.6, 0.01, 2.0, 3.6, 0.17, 5.6,
                Material.water(0.80, 0.92, 1.00, 1.333));

        scene.build();
        return scene;
    }
}
