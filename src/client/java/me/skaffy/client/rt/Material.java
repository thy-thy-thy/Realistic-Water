package me.skaffy.client.rt;

/**
 * Immutable surface description used by the path tracer.
 *
 * <p>Materials are built through the static factory methods
 * ({@link #diffuse}, {@link #metal}, {@link #glass}, {@link #water},
 * {@link #emissive}). All colours are <b>linear</b> RGB values, i.e. no gamma
 * encoded sRGB values should be passed in.</p>
 *
 * <p>The fields have the following meaning:</p>
 * <ul>
 *     <li>{@code albedo} - base colour for diffuse surfaces, F0 for metals and
 *     the Beer-Lambert absorption tint for transmissive materials.</li>
 *     <li>{@code roughness} - GGX roughness in {@code [0, 1]} for metals.</li>
 *     <li>{@code metallic} - 1 for conductors, 0 for dielectrics.</li>
 *     <li>{@code transmission} - 1 for refractive materials, 0 for opaque
 *     ones.</li>
 *     <li>{@code ior} - index of refraction for transmissive materials.</li>
 *     <li>{@code emissionStrength} / {@code emissionColor} - emitted radiance
 *     (linear RGB = colour * strength).</li>
 * </ul>
 */
public final class Material {

    private final Vec3 albedo;
    private final double roughness;
    private final double metallic;
    private final double transmission;
    private final double ior;
    private final Vec3 emissionColor;
    private final double emissionStrength;

    private Material(Vec3 albedo, double roughness, double metallic, double transmission,
                     double ior, Vec3 emissionColor, double emissionStrength) {
        this.albedo = albedo;
        this.roughness = roughness;
        this.metallic = metallic;
        this.transmission = transmission;
        this.ior = ior;
        this.emissionColor = emissionColor;
        this.emissionStrength = emissionStrength;
    }

    /**
     * Lambertian, opaque surface.
     *
     * @param r linear red albedo in {@code [0, 1]}
     * @param g linear green albedo in {@code [0, 1]}
     * @param b linear blue albedo in {@code [0, 1]}
     * @return the material
     */
    public static Material diffuse(double r, double g, double b) {
        return new Material(new Vec3(r, g, b).clamp(0.0, 1.0), 1.0, 0.0, 0.0, 1.0, Vec3.ZERO, 0.0);
    }

    /**
     * Microfacet conductor.
     *
     * @param r linear F0 red
     * @param g linear F0 green
     * @param b linear F0 blue
     * @param roughness GGX roughness in {@code [0, 1]} (0 is a perfect mirror)
     * @return the material
     */
    public static Material metal(double r, double g, double b, double roughness) {
        return new Material(new Vec3(r, g, b).clamp(0.0, 1.0),
                clamp01(roughness), 1.0, 0.0, 1.5, Vec3.ZERO, 0.0);
    }

    /**
     * Tinted glass, i.e. a smooth dielectric with Fresnel reflection.
     *
     * @param r linear absorption tint red (use 1.0 for clear glass)
     * @param g linear absorption tint green
     * @param b linear absorption tint blue
     * @param ior index of refraction (1.5 for typical glass)
     * @return the material
     */
    public static Material glass(double r, double g, double b, double ior) {
        return new Material(new Vec3(r, g, b).clamp(0.0, 1.0), 0.0, 0.0, 1.0, ior, Vec3.ZERO, 0.0);
    }

    /**
     * Emissive surface. The surface does not scatter any light.
     *
     * @param r linear emission red
     * @param g linear emission green
     * @param b linear emission blue
     * @param strength multiplier applied to the colour
     * @return the material
     */
    public static Material emissive(double r, double g, double b, double strength) {
        return new Material(new Vec3(0.0, 0.0, 0.0), 0.0, 0.0, 0.0, 1.0,
                new Vec3(r, g, b).clamp(0.0, Double.MAX_VALUE), strength);
    }

    /**
     * Transmissive, refractive liquid with a smooth (roughness 0) interface.
     * Use it for water pools: geometry must be closed so the ray can leave the
     * medium again.
     *
     * @param r linear absorption tint red
     * @param g linear absorption tint green
     * @param b linear absorption tint blue
     * @param ior index of refraction (1.333 for water)
     * @return the material
     */
    public static Material water(double r, double g, double b, double ior) {
        return new Material(new Vec3(r, g, b).clamp(0.0, 1.0), 0.0, 0.0, 1.0, ior, Vec3.ZERO, 0.0);
    }

    /** Linear base colour / F0 / absorption tint. */
    public Vec3 albedo() {
        return albedo;
    }

    /** GGX roughness. */
    public double roughness() {
        return roughness;
    }

    /** 1 for conductors, 0 for dielectrics. */
    public double metallic() {
        return metallic;
    }

    /** 1 for refractive materials, 0 for opaque ones. */
    public double transmission() {
        return transmission;
    }

    /** Index of refraction. */
    public double ior() {
        return ior;
    }

    /** Linear emission colour. */
    public Vec3 emissionColor() {
        return emissionColor;
    }

    /** Emitted radiance multiplier. */
    public double emissionStrength() {
        return emissionStrength;
    }

    /** Emitted radiance (colour times strength). */
    public Vec3 emission() {
        return emissionColor.mul(emissionStrength);
    }

    /** True when this material emits light. */
    public boolean isEmissive() {
        return emissionStrength > 0.0;
    }

    /** True when this material refracts light. */
    public boolean isTransmissive() {
        return transmission > 0.0;
    }

    private static double clamp01(double v) {
        return v < 0.0 ? 0.0 : (v > 1.0 ? 1.0 : v);
    }
}
