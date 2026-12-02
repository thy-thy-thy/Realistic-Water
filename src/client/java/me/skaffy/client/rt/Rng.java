package me.skaffy.client.rt;

/**
 * Tiny deterministic pseudo random number generator (SplitMix64) used to derive
 * one independent random stream per pixel and per sample.
 *
 * <p>Because every {@code (seed, pixel, sample)} triple maps to a fixed stream,
 * rendering is exactly deterministic for a given seed no matter how the rows are
 * distributed over threads.</p>
 */
final class Rng {

    private long state;

    Rng(long seed) {
        this.state = seed;
    }

    /** Resets this generator to the given stream seed. */
    void seed(long seed) {
        this.state = seed;
    }

    /** Advances the stream and returns 64 random bits. */
    long nextLong() {
        state += 0x9E3779B97F4A7C15L;
        long z = state;
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }

    /** Uniform double in {@code [0, 1)}. */
    double nextDouble() {
        return (nextLong() >>> 11) * 0x1.0p-53;
    }
}
