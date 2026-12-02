package me.skaffy.client.rt;

/**
 * Anything the scene can intersect.
 *
 * <p>Implementations must be completely immutable, because a {@link Scene} is
 * traversed concurrently by every render thread once it has been built.</p>
 */
public interface Primitive {

    /**
     * Intersects a ray with this primitive.
     *
     * @param ray the ray (unit direction)
     * @param tMin lower bound of the accepted ray parameter
     * @param tMax upper bound of the accepted ray parameter
     * @param out mutable hit record filled when this method returns {@code true}
     * @return {@code true} when an intersection with {@code tMin <= t <= tMax}
     *         exists and {@code out} has been filled
     */
    boolean intersect(Ray ray, double tMin, double tMax, Hit out);
}
