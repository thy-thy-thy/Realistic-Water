package me.skaffy.client.rt;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.ForkJoinWorkerThread;
import java.util.stream.IntStream;
import javax.imageio.ImageIO;

/**
 * Multithreaded progressive CPU path tracer.
 *
 * <p>The tracer accumulates <b>linear</b> radiance into a float buffer and only
 * applies exposure, a filmic tone curve and gamma correction in {@link #toRgb()}.
 * Calling {@link #render(Camera, int, long)} repeatedly progressively refines the
 * image; {@link #reset()} clears the accumulation.</p>
 *
 * <p>Rendering is deterministic for a given seed: every pixel/sample pair gets
 * its own independent pseudo random stream, so distributing rows over threads
 * (or a different number of threads) does not change the result.</p>
 *
 * <p>Light transport features:</p>
 * <ul>
 *     <li>up to {@link #DEFAULT_MAX_BOUNCES} bounces, configurable;</li>
 *     <li>Russian roulette after three bounces;</li>
 *     <li>cosine weighted diffuse BRDF;</li>
 *     <li>GGX/Smith microfacet metals with importance sampled roughness;</li>
 *     <li>Fresnel dielectrics with refraction, total internal reflection and
 *     Beer-Lambert absorption;</li>
 *     <li>next event estimation towards the sun disk with shadow rays;</li>
 *     <li>procedural sky gradient on misses, with the sun disk itself visible
 *     only to primary camera rays (so direct sunlight is never double counted
 *     and never sampled as a rare specular spike);</li>
 *     <li>firefly clamping of indirect contributions, capped by a hard
 *     per-sample radiance clamp.</li>
 * </ul>
 */
public final class PathTracer {

    /** Default number of light bounces. */
    public static final int DEFAULT_MAX_BOUNCES = 8;

    private static final double PI = Math.PI;
    private static final double INFINITY = Double.POSITIVE_INFINITY;
    private static final double MIRROR_ROUGHNESS = 0.05;
    private static final double ABSORPTION_SCALE = 0.6;
    private static final double MAX_THROUGHPUT = 32.0;
    /**
     * Maximum radiance a single path may contribute. Together with the indirect
     * firefly clamp this removes Monte-Carlo spikes ("fireflies"), while direct
     * sunlight (orders of magnitude above this value) still tone maps to white.
     */
    private static final double MAX_SAMPLE_RADIANCE = 4.0;
    /**
     * Sun next-event estimation on a low-roughness metal can land very close to
     * the GGX specular peak, where the BRDF value (and therefore the estimator
     * variance) explodes. The highlight still saturates to white at this clamp,
     * but isolated spikes no longer survive.
     */
    private static final double METAL_NEE_CLAMP = 2.0;

    private final Scene scene;
    private final int width;
    private final int height;
    private final float[] accumulation;
    private final Object mergeLock = new Object();

    private long samplesDone = 0L;
    private int maxBounces = DEFAULT_MAX_BOUNCES;
    private double exposure = 1.0;
    private double fireflyClamp = 4.0;
    private ForkJoinPool pool;

    /**
     * Creates a tracer for a scene.
     *
     * <p>If the scene has not been built yet, {@link Scene#build()} is called
     * automatically.</p>
     *
     * @param scene scene to render
     * @param width image width in pixels
     * @param height image height in pixels
     */
    public PathTracer(Scene scene, int width, int height) {
        if (scene == null) {
            throw new NullPointerException("scene");
        }
        if (width <= 0 || height <= 0) {
            throw new IllegalArgumentException("image size must be positive: " + width + "x" + height);
        }
        if (!scene.isBuilt()) {
            scene.build();
        }
        this.scene = scene;
        this.width = width;
        this.height = height;
        this.accumulation = new float[width * height * 3];
    }

    /** Image width in pixels. */
    public int width() {
        return width;
    }

    /** Image height in pixels. */
    public int height() {
        return height;
    }

    /** Number of samples accumulated so far. */
    public int accumulatedSamples() {
        synchronized (mergeLock) {
            return (int) Math.min(Integer.MAX_VALUE, samplesDone);
        }
    }

    /** Maximum number of light bounces per path. */
    public int maxBounces() {
        return maxBounces;
    }

    /**
     * Sets the maximum number of light bounces per path.
     *
     * @param bounces at least 1 (values above 4 are recommended)
     */
    public void setMaxBounces(int bounces) {
        this.maxBounces = Math.max(1, Math.min(64, bounces));
    }

    /** Exposure multiplier applied before tone mapping. */
    public double exposure() {
        return exposure;
    }

    /**
     * Sets the exposure multiplier applied before tone mapping.
     *
     * @param exposure positive exposure value
     */
    public void setExposure(double exposure) {
        if (!(exposure > 0.0) || Double.isInfinite(exposure)) {
            throw new IllegalArgumentException("exposure must be positive and finite: " + exposure);
        }
        this.exposure = exposure;
    }

    /** Maximum indirect radiance contribution (firefly clamp). */
    public double fireflyClamp() {
        return fireflyClamp;
    }

    /**
     * Sets the maximum radiance a single indirect contribution may add. This
     * suppresses fireflies at the cost of slightly damped caustics.
     *
     * @param clamp positive clamp value
     */
    public void setFireflyClamp(double clamp) {
        if (!(clamp > 0.0) || Double.isInfinite(clamp)) {
            throw new IllegalArgumentException("firefly clamp must be positive and finite: " + clamp);
        }
        this.fireflyClamp = clamp;
    }

    /** Clears the accumulated image and the sample counter. */
    public void reset() {
        synchronized (mergeLock) {
            Arrays.fill(accumulation, 0.0f);
            samplesDone = 0L;
        }
    }

    /**
     * Traces {@code samplesPerPass} new samples per pixel and accumulates them.
     *
     * <p>Safe to call repeatedly to progressively refine the image (each pass
     * uses different sample indices, hence different random streams). The call
     * blocks until all rows have been rendered and uses every available CPU
     * core.</p>
     *
     * @param camera camera to render from
     * @param samplesPerPass samples per pixel for this pass
     * @param seed deterministic seed
     */
    public void render(Camera camera, int samplesPerPass, long seed) {
        if (camera == null) {
            throw new NullPointerException("camera");
        }
        if (samplesPerPass <= 0) {
            return;
        }
        final long firstSample;
        synchronized (mergeLock) {
            firstSample = samplesDone;
        }

        ForkJoinPool executor = pool();
        try {
            executor.submit(() -> IntStream.range(0, height).parallel()
                    .forEach(row -> renderRow(camera, row, firstSample, samplesPerPass, seed))).get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("render interrupted", e);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof RuntimeException runtime) {
                throw runtime;
            }
            if (cause instanceof Error error) {
                throw error;
            }
            throw new IllegalStateException("render failed", cause);
        }

        synchronized (mergeLock) {
            samplesDone = firstSample + samplesPerPass;
        }
    }

    private ForkJoinPool pool() {
        synchronized (mergeLock) {
            if (pool == null || pool.isShutdown()) {
                int cores = Math.max(1, Runtime.getRuntime().availableProcessors());
                pool = new ForkJoinPool(cores, task -> {
                    ForkJoinWorkerThread worker = ForkJoinPool.defaultForkJoinWorkerThreadFactory.newThread(task);
                    worker.setDaemon(true);
                    worker.setName("rt-worker-" + worker.getPoolIndex());
                    return worker;
                }, null, false);
            }
            return pool;
        }
    }

    /** Releases the render thread pool. It is recreated on the next render. */
    public void close() {
        ForkJoinPool executor;
        synchronized (mergeLock) {
            executor = pool;
            pool = null;
        }
        if (executor != null) {
            executor.shutdown();
        }
    }

    // ------------------------------------------------------------------
    // Row rendering
    // ------------------------------------------------------------------

    private void renderRow(Camera camera, int row, long firstSample, int samplesInPass, long seed) {
        PathState st = new PathState();
        double[] rowAccum = new double[width * 3];
        double aspect = width / (double) height;
        double invWidth = 1.0 / width;
        double invHeight = 1.0 / height;

        for (int s = 0; s < samplesInPass; s++) {
            long sampleIndex = firstSample + s;
            for (int x = 0; x < width; x++) {
                int pixelIndex = row * width + x;
                st.rng.seed(sampleSeed(seed, pixelIndex, sampleIndex));
                double u = (x + st.rng.nextDouble()) * invWidth;
                double v = (row + st.rng.nextDouble()) * invHeight;
                camera.primaryRay(u, v, aspect, st.ray);
                tracePath(st, rowAccum, x * 3);
            }
        }

        synchronized (mergeLock) {
            int base = row * width * 3;
            for (int i = 0; i < rowAccum.length; i++) {
                accumulation[base + i] += (float) rowAccum[i];
            }
        }
    }

    /** Derives an independent, deterministic random stream per pixel and sample. */
    private static long sampleSeed(long seed, int pixelIndex, long sampleIndex) {
        long h = seed;
        h ^= mix(0x9E3779B97F4A7C15L * (pixelIndex + 1L));
        h ^= mix(0xC2B2AE3D27D4EB4FL * (sampleIndex + 1L));
        return mix(h);
    }

    private static long mix(long z) {
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }

    // ------------------------------------------------------------------
    // Path tracing
    // ------------------------------------------------------------------

    private void tracePath(PathState st, double[] out, int offset) {
        final Ray ray = st.ray;
        final Hit hit = st.hit;

        Vec3 radiance = Vec3.ZERO;
        Vec3 throughput = Vec3.ONE;
        Vec3 mediumSigma = null;
        boolean specular = true;

        for (int bounce = 0; ; bounce++) {
            if (!scene.intersect(ray, 0.0, INFINITY, hit)) {
                Vec3 sky = scene.skyRadiance(ray.direction());
                // The sun disk itself is only visible to primary (camera) rays.
                // Every other light path gets sunlight through next event
                // estimation, so a specular hit on the disk can never inject a
                // huge, rare radiance spike into the image.
                if (specular && bounce == 0) {
                    sky = sky.add(scene.sunDiskRadiance(ray.direction()));
                }
                radiance = clampedAdd(radiance, throughput.mul(sky),
                        bounce == 0 ? INFINITY : fireflyClamp);
                break;
            }

            // Beer-Lambert absorption over the segment travelled inside a medium.
            if (mediumSigma != null) {
                throughput = throughput.mul(attenuate(mediumSigma, hit.t));
                if (throughput.maxComponent() <= 0.0) {
                    break;
                }
            }

            final Material mat = hit.material;
            final Vec3 p = hit.point();
            final Vec3 n = hit.normal();
            final Vec3 dir = ray.direction();
            final Vec3 wo = dir.negate();
            final double cosI = -dir.dot(n);
            if (cosI <= 0.0) {
                break;
            }

            if (mat.isEmissive()) {
                radiance = clampedAdd(radiance, throughput.mul(mat.emission()),
                        bounce == 0 ? INFINITY : fireflyClamp);
                break;
            }

            final boolean lastVertex = bounce >= maxBounces;
            final double roughness = mat.roughness();

            if (mat.isTransmissive()) {
                if (lastVertex) {
                    break;
                }
                double ior = Math.max(1.0e-3, mat.ior());
                boolean entering = !hit.backFace;
                double etaI = entering ? 1.0 : ior;
                double etaT = entering ? ior : 1.0;
                double sin2T = (etaI * etaI) / (etaT * etaT) * Math.max(0.0, 1.0 - cosI * cosI);
                boolean totalInternalReflection = sin2T > 1.0;
                double fresnel = totalInternalReflection ? 1.0 : fresnelDielectric(cosI, etaI, etaT);
                boolean reflect = totalInternalReflection || st.rng.nextDouble() < fresnel;

                Vec3 newDir;
                if (reflect) {
                    newDir = dir.add(n.mul(2.0 * cosI)).normalized();
                } else {
                    double cosT = Math.sqrt(Math.max(0.0, 1.0 - sin2T));
                    double eta = etaI / etaT;
                    newDir = dir.mul(eta).add(n.mul(eta * cosI - cosT)).normalized();
                }
                if (entering) {
                    if (!reflect) {
                        mediumSigma = absorptionSigma(mat);
                    }
                } else if (!reflect) {
                    mediumSigma = null;
                }
                ray.set(offsetPoint(p, n, newDir), newDir);
                specular = true;
            } else if (mat.metallic() > 0.0) {
                if (lastVertex) {
                    if (roughness >= MIRROR_ROUGHNESS) {
                        radiance = clampedAdd(radiance,
                                throughput.mul(directSunMetal(st, p, n, wo, mat, roughness)), fireflyClamp);
                    }
                    break;
                }
                if (roughness < MIRROR_ROUGHNESS) {
                    Vec3 newDir = dir.add(n.mul(2.0 * cosI)).normalized();
                    throughput = throughput.mul(mat.albedo());
                    if (throughput.maxComponent() <= 0.0) {
                        break;
                    }
                    ray.set(offsetPoint(p, n, newDir), newDir);
                    specular = true;
                } else {
                    radiance = clampedAdd(radiance,
                            throughput.mul(directSunMetal(st, p, n, wo, mat, roughness)), fireflyClamp);
                    Vec3 weight = scatterGgx(st, p, n, wo, mat, roughness, ray);
                    if (weight.maxComponent() <= 0.0) {
                        break;
                    }
                    throughput = throughput.mul(weight);
                    specular = false;
                }
            } else {
                radiance = clampedAdd(radiance,
                        throughput.mul(directSunDiffuse(st, p, n, mat)), fireflyClamp);
                if (lastVertex) {
                    break;
                }
                Vec3 newDir = sampleCosineHemisphere(st, n);
                throughput = throughput.mul(mat.albedo());
                if (throughput.maxComponent() <= 0.0) {
                    break;
                }
                ray.set(offsetPoint(p, n, newDir), newDir);
                specular = false;
            }

            // Russian roulette after three bounces, unbiased because the
            // throughput is divided by the survival probability.
            if (bounce >= 3) {
                double survival = Math.min(0.95, Math.max(0.05, throughput.maxComponent()));
                if (st.rng.nextDouble() >= survival) {
                    break;
                }
                throughput = throughput.div(survival);
            }
            double maxThroughput = throughput.maxComponent();
            if (maxThroughput > MAX_THROUGHPUT) {
                throughput = throughput.mul(MAX_THROUGHPUT / maxThroughput);
            }
        }

        // Final per-sample firefly clamp. Direct sunlight is orders of magnitude
        // above this value, so the sun and its highlights still tone map to white.
        double maxRadiance = radiance.maxComponent();
        if (maxRadiance > MAX_SAMPLE_RADIANCE) {
            radiance = radiance.mul(MAX_SAMPLE_RADIANCE / maxRadiance);
        }

        out[offset] += radiance.x();
        out[offset + 1] += radiance.y();
        out[offset + 2] += radiance.z();
    }

    /** Cosine weighted hemisphere sample around {@code n}. */
    private Vec3 sampleCosineHemisphere(PathState st, Vec3 n) {
        double u1 = st.rng.nextDouble();
        double u2 = st.rng.nextDouble();
        double r = Math.sqrt(u1);
        double phi = 2.0 * PI * u2;
        double x = r * Math.cos(phi);
        double y = r * Math.sin(phi);
        double z = Math.sqrt(Math.max(0.0, 1.0 - u1));
        return st.onb.set(n).toWorld(x, y, z);
    }

    /** Sun visibility test used by next event estimation. */
    private boolean shadowVisible(PathState st, Vec3 p, Vec3 n, Vec3 lightDir) {
        Vec3 origin = offsetPoint(p, n, lightDir);
        Ray shadowRay = st.shadowRay;
        shadowRay.set(origin.x(), origin.y(), origin.z(), lightDir.x(), lightDir.y(), lightDir.z());
        return !scene.occluded(shadowRay, 0.0, INFINITY, st.shadowHit);
    }

    /** Next event estimation for a Lambertian surface. */
    private Vec3 directSunDiffuse(PathState st, Vec3 p, Vec3 n, Material mat) {
        if (!scene.hasSun() || n.dot(scene.sunDirection()) <= 0.0) {
            return Vec3.ZERO;
        }
        Vec3 lightDir = scene.sampleSunDirection(st.rng.nextDouble(), st.rng.nextDouble());
        double ndl = n.dot(lightDir);
        if (ndl <= 0.0) {
            return Vec3.ZERO;
        }
        if (!shadowVisible(st, p, n, lightDir)) {
            return Vec3.ZERO;
        }
        Vec3 irradiance = scene.sunRadiance().mul(scene.sunSolidAngle());
        return mat.albedo().mul(ndl / PI).mul(irradiance);
    }

    /** Next event estimation for a GGX metal. */
    private Vec3 directSunMetal(PathState st, Vec3 p, Vec3 n, Vec3 wo, Material mat, double roughness) {
        if (!scene.hasSun() || n.dot(scene.sunDirection()) <= 0.0) {
            return Vec3.ZERO;
        }
        Vec3 lightDir = scene.sampleSunDirection(st.rng.nextDouble(), st.rng.nextDouble());
        double ndl = n.dot(lightDir);
        if (ndl <= 0.0) {
            return Vec3.ZERO;
        }
        if (!shadowVisible(st, p, n, lightDir)) {
            return Vec3.ZERO;
        }
        Vec3 brdfTimesCos = ggxBrdfTimesCos(n, wo, lightDir, roughness, mat.albedo());
        Vec3 irradiance = scene.sunRadiance().mul(scene.sunSolidAngle());
        Vec3 contribution = brdfTimesCos.mul(irradiance);
        double peak = contribution.maxComponent();
        if (peak > METAL_NEE_CLAMP) {
            contribution = contribution.mul(METAL_NEE_CLAMP / peak);
        }
        return contribution;
    }

    // ------------------------------------------------------------------
    // Microfacet / dielectric helpers
    // ------------------------------------------------------------------

    /**
     * Samples the <b>visible</b> GGX normal distribution (Heitz 2018) and
     * returns the outgoing reflected direction.
     *
     * <p>Visible-normal sampling is important here: plain NDF sampling produces
     * weights proportional to {@code (wo . h) / ((n . wo) * (n . h))}, which
     * explodes for grazing half vectors and causes white fireflies. With VNDF
     * sampling the weight collapses to</p>
     * <pre>w = F * G1(wi)</pre>
     * <p>which is bounded by one.</p>
     *
     * <p>Writes the new ray into {@code ray} on success.</p>
     *
     * @return the throughput weight, or {@link Vec3#ZERO} when sampling failed
     */
    private Vec3 scatterGgx(PathState st, Vec3 p, Vec3 n, Vec3 wo, Material mat,
                            double roughness, Ray ray) {
        double alpha = Math.max(roughness * roughness, 1.0e-4);
        st.onb.set(n);
        Vec3 woLocal = st.onb.toLocal(wo);

        // Stretch the view direction into the hemispherical configuration.
        double vx = alpha * woLocal.x();
        double vy = alpha * woLocal.y();
        double vz = woLocal.z();
        double vLen = Math.sqrt(vx * vx + vy * vy + vz * vz);
        if (vLen <= 1.0e-12) {
            return Vec3.ZERO;
        }
        vx /= vLen;
        vy /= vLen;
        vz /= vLen;

        // Orthonormal basis around the stretched view direction.
        double lensq = vx * vx + vy * vy;
        double t1x;
        double t1y;
        double t1z;
        if (lensq > 0.0) {
            double inv = 1.0 / Math.sqrt(lensq);
            t1x = -vy * inv;
            t1y = vx * inv;
            t1z = 0.0;
        } else {
            t1x = 1.0;
            t1y = 0.0;
            t1z = 0.0;
        }
        double t2x = vy * t1z - vz * t1y;
        double t2y = vz * t1x - vx * t1z;
        double t2z = vx * t1y - vy * t1x;

        for (int attempt = 0; attempt < 4; attempt++) {
            double r = Math.sqrt(st.rng.nextDouble());
            double phi = 2.0 * PI * st.rng.nextDouble();
            double p1 = r * Math.cos(phi);
            double p2 = r * Math.sin(phi);
            double s = 0.5 * (1.0 + vz);
            p2 = (1.0 - s) * Math.sqrt(Math.max(0.0, 1.0 - p1 * p1)) + s * p2;
            double p3 = Math.sqrt(Math.max(0.0, 1.0 - p1 * p1 - p2 * p2));

            double hx = p1 * t1x + p2 * t2x + p3 * vx;
            double hy = p1 * t1y + p2 * t2y + p3 * vy;
            double hz = p1 * t1z + p2 * t2z + p3 * vz;

            double ex = alpha * hx;
            double ey = alpha * hy;
            double ez = Math.max(0.0, hz);
            double eLen = Math.sqrt(ex * ex + ey * ey + ez * ez);
            if (eLen <= 1.0e-12) {
                continue;
            }
            Vec3 h = st.onb.toWorld(ex / eLen, ey / eLen, ez / eLen);
            double voH = wo.dot(h);
            if (voH <= 0.0) {
                continue;
            }
            Vec3 wi = h.mul(2.0 * voH).sub(wo);
            double noI = n.dot(wi);
            if (noI <= 0.0) {
                continue;
            }
            Vec3 weight = fresnelSchlick(mat.albedo(), voH).mul(smithG1(noI, alpha));
            if (weight.maxComponent() <= 0.0) {
                continue;
            }
            ray.set(offsetPoint(p, n, wi), wi);
            return weight;
        }
        return Vec3.ZERO;
    }

    /** Returns {@code BRDF * (n . wi)} for the GGX/Smith conductor model. */
    private static Vec3 ggxBrdfTimesCos(Vec3 n, Vec3 wo, Vec3 wi, double roughness, Vec3 f0) {
        double noO = n.dot(wo);
        double noI = n.dot(wi);
        if (noO <= 0.0 || noI <= 0.0) {
            return Vec3.ZERO;
        }
        Vec3 half = wo.add(wi);
        double halfLenSq = half.lengthSquared();
        if (halfLenSq <= 1.0e-300) {
            return Vec3.ZERO;
        }
        Vec3 h = half.mul(1.0 / Math.sqrt(halfLenSq));
        double noH = Math.max(0.0, n.dot(h));
        double voH = Math.max(0.0, wo.dot(h));

        double alpha = Math.max(roughness * roughness, 1.0e-4);
        double alpha2 = alpha * alpha;
        double denom = noH * noH * (alpha2 - 1.0) + 1.0;
        double d = alpha2 / (PI * denom * denom);
        double g2 = smithG1(noO, alpha) * smithG1(noI, alpha);
        Vec3 f = fresnelSchlick(f0, voH);
        return f.mul(d * g2 / (4.0 * noO));
    }

    /** Smith GGX masking function for a single direction. */
    private static double smithG1(double noX, double alpha) {
        if (noX <= 0.0) {
            return 0.0;
        }
        double alpha2 = alpha * alpha;
        return 2.0 * noX / (noX + Math.sqrt(alpha2 + (1.0 - alpha2) * noX * noX));
    }

    /** Schlick approximation of the Fresnel reflectance. */
    private static Vec3 fresnelSchlick(Vec3 f0, double cosTheta) {
        double c = Math.max(0.0, Math.min(1.0, cosTheta));
        double m = Math.pow(1.0 - c, 5.0);
        return f0.add(Vec3.ONE.sub(f0).mul(m));
    }

    /** Exact unpolarised Fresnel reflectance of a dielectric interface. */
    private static double fresnelDielectric(double cosI, double etaI, double etaT) {
        double sinT2 = (etaI * etaI) / (etaT * etaT) * Math.max(0.0, 1.0 - cosI * cosI);
        if (sinT2 >= 1.0) {
            return 1.0;
        }
        double cosT = Math.sqrt(1.0 - sinT2);
        double rs = (etaI * cosI - etaT * cosT) / (etaI * cosI + etaT * cosT);
        double rp = (etaT * cosI - etaI * cosT) / (etaT * cosI + etaI * cosT);
        return 0.5 * (rs * rs + rp * rp);
    }

    /**
     * Beer-Lambert absorption coefficients derived from the material tint:
     * clears tints approach zero absorption, darker tints absorb more.
     */
    private static Vec3 absorptionSigma(Material mat) {
        Vec3 tint = mat.albedo().clamp(0.02, 0.995);
        return new Vec3(
                -Math.log(tint.x()) * ABSORPTION_SCALE,
                -Math.log(tint.y()) * ABSORPTION_SCALE,
                -Math.log(tint.z()) * ABSORPTION_SCALE);
    }

    /** Exponential Beer-Lambert attenuation over a distance. */
    private static Vec3 attenuate(Vec3 sigma, double distance) {
        return new Vec3(
                Math.exp(-sigma.x() * distance),
                Math.exp(-sigma.y() * distance),
                Math.exp(-sigma.z() * distance));
    }

    /** Self intersection epsilon, scaled so it also works for large scenes. */
    private static double surfaceEpsilon(Vec3 p) {
        double m = Math.max(Math.abs(p.x()), Math.max(Math.abs(p.y()), Math.abs(p.z())));
        return 1.0e-4 * Math.max(1.0, m);
    }

    /** Offsets a surface point along its normal to the side the ray leaves towards. */
    private static Vec3 offsetPoint(Vec3 p, Vec3 n, Vec3 dir) {
        double sign = dir.dot(n) >= 0.0 ? 1.0 : -1.0;
        return p.add(n.mul(sign * surfaceEpsilon(p)));
    }

    /** Adds {@code b} to {@code a}, scaling it down if it exceeds {@code limit}. */
    private static Vec3 clampedAdd(Vec3 a, Vec3 b, double limit) {
        double max = b.maxComponent();
        if (max <= limit || max <= 0.0) {
            return a.add(b);
        }
        return a.add(b.mul(limit / max));
    }

    // ------------------------------------------------------------------
    // Output
    // ------------------------------------------------------------------

    /**
     * Tone maps and gamma corrects the accumulated image.
     *
     * @return {@code 0xAARRGGBB} pixels, row major, length {@code width * height}
     */
    public int[] toRgb() {
        long samples;
        synchronized (mergeLock) {
            samples = Math.max(1L, samplesDone);
        }
        double invSamples = 1.0 / samples;
        int[] pixels = new int[width * height];
        for (int i = 0; i < pixels.length; i++) {
            double r = accumulation[i * 3] * invSamples * exposure;
            double g = accumulation[i * 3 + 1] * invSamples * exposure;
            double b = accumulation[i * 3 + 2] * invSamples * exposure;
            int ir = toByte(r);
            int ig = toByte(g);
            int ib = toByte(b);
            pixels[i] = 0xFF000000 | (ir << 16) | (ig << 8) | ib;
        }
        return pixels;
    }

    /** Applies the ACES filmic curve and gamma 2.2 to a linear channel. */
    private static int toByte(double linear) {
        double x = Math.max(0.0, linear);
        // ACES filmic approximation (Narkowicz 2015).
        double mapped = (x * (2.51 * x + 0.03)) / (x * (2.43 * x + 0.59) + 0.14);
        mapped = Math.max(0.0, Math.min(1.0, mapped));
        double encoded = Math.pow(mapped, 1.0 / 2.2);
        int value = (int) Math.round(encoded * 255.0);
        return value < 0 ? 0 : (value > 255 ? 255 : value);
    }

    /**
     * Writes the current image as an 8 bit PNG, creating parent directories as
     * needed.
     *
     * @param file destination file
     * @throws IOException when the image cannot be written
     */
    public void writePng(Path file) throws IOException {
        if (file == null) {
            throw new NullPointerException("file");
        }
        Path absolute = file.toAbsolutePath();
        Path parent = absolute.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        int[] pixels = toRgb();
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        image.setRGB(0, 0, width, height, pixels, 0, width);
        ImageIO.write(image, "png", absolute.toFile());
    }

    // ------------------------------------------------------------------
    // Per-thread scratch state
    // ------------------------------------------------------------------

    /** All mutable per-thread state needed while tracing one row. */
    private static final class PathState {
        final Ray ray = new Ray();
        final Ray shadowRay = new Ray();
        final Hit hit = new Hit();
        final Hit shadowHit = new Hit();
        final Rng rng = new Rng(1L);
        final Onb onb = new Onb();
    }
}
