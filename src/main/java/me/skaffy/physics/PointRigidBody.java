package me.skaffy.physics;

import org.joml.Vector3d;

/**
 * A massless-ish point used as a joint in multi-body constraint chains such as ropes.
 * It has no cells, so it never collides; it only falls and pulls its segments.
 */
public final class PointRigidBody {
	public static final double POINT_MASS = 0.1;

	/** {@code base} is only used as context for the chain the point belongs to. */
	public static RigidBody create(RigidBody base, Vector3d position) {
		RigidBody body = new RigidBody();
		body.pos.set(position.x, position.y, position.z);
		body.vel.zero();
		body.ang.zero();
		body.rot.set(0, 0, 0, 1);
		body.mass = POINT_MASS;
		body.invMass = 1.0 / POINT_MASS;
		body.invInertiaLocal.zero();
		body.invInertiaWorld.zero();
		body.updateDerived();
		return body;
	}
}
