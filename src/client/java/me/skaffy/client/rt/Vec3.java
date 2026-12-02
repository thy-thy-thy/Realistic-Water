package me.skaffy.client.rt;

/**
 * Minimal immutable three component vector of {@code double}s.
 *
 * <p>This type exists so the CPU path tracer stays completely independent from
 * Minecraft and JOML: everything in the {@code me.skaffy.client.rt} package is
 * plain Java and can therefore be compiled and tested with a bare
 * {@code javac} invocation.</p>
 */
public record Vec3(double x, double y, double z) {

    /** The zero vector. */
    public static final Vec3 ZERO = new Vec3(0.0, 0.0, 0.0);
    /** The all ones vector (also used as a neutral throughput). */
    public static final Vec3 ONE = new Vec3(1.0, 1.0, 1.0);
    /** Conventional world up direction. */
    public static final Vec3 UP = new Vec3(0.0, 1.0, 0.0);

    /** Component wise addition. */
    public Vec3 add(Vec3 o) {
        return new Vec3(x + o.x, y + o.y, z + o.z);
    }

    /** Component wise subtraction. */
    public Vec3 sub(Vec3 o) {
        return new Vec3(x - o.x, y - o.y, z - o.z);
    }

    /** Uniform scaling. */
    public Vec3 mul(double s) {
        return new Vec3(x * s, y * s, z * s);
    }

    /** Component wise multiplication (used for colours / attenuation). */
    public Vec3 mul(Vec3 o) {
        return new Vec3(x * o.x, y * o.y, z * o.z);
    }

    /** Uniform division. */
    public Vec3 div(double s) {
        return new Vec3(x / s, y / s, z / s);
    }

    /** Negation. */
    public Vec3 negate() {
        return new Vec3(-x, -y, -z);
    }

    /** Dot product. */
    public double dot(Vec3 o) {
        return x * o.x + y * o.y + z * o.z;
    }

    /** Cross product ({@code this} x {@code o}). */
    public Vec3 cross(Vec3 o) {
        return new Vec3(y * o.z - z * o.y, z * o.x - x * o.z, x * o.y - y * o.x);
    }

    /** Squared Euclidean length. */
    public double lengthSquared() {
        return x * x + y * y + z * z;
    }

    /** Euclidean length. */
    public double length() {
        return Math.sqrt(lengthSquared());
    }

    /**
     * Returns a unit length copy of this vector, or {@link #ZERO} when the
     * vector is degenerate.
     */
    public Vec3 normalized() {
        double len = length();
        if (len <= 1.0e-300) {
            return ZERO;
        }
        double inv = 1.0 / len;
        return new Vec3(x * inv, y * inv, z * inv);
    }

    /** Largest component of this vector. */
    public double maxComponent() {
        return Math.max(x, Math.max(y, z));
    }

    /** Smallest component of this vector. */
    public double minComponent() {
        return Math.min(x, Math.min(y, z));
    }

    /** Linear interpolation from {@code this} (t = 0) to {@code o} (t = 1). */
    public Vec3 lerp(Vec3 o, double t) {
        return new Vec3(x + (o.x - x) * t, y + (o.y - y) * t, z + (o.z - z) * t);
    }

    /** Returns a vector whose components are clamped into {@code [min, max]}. */
    public Vec3 clamp(double min, double max) {
        return new Vec3(clampComponent(x, min, max), clampComponent(y, min, max), clampComponent(z, min, max));
    }

    private static double clampComponent(double v, double min, double max) {
        return v < min ? min : (v > max ? max : v);
    }
}
