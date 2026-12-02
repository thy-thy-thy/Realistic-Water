package me.skaffy.physics;

import java.util.List;
import org.joml.Vector3d;

/**
 * A joint between two bodies. Anchors live in each body's local grid space, the same
 * space {@link RigidBody#toWorld} works in, so a cell-less point body can act as a
 * plain pin.
 */
public abstract class Constraint {
	public final RigidBody bodyA;
	public final RigidBody bodyB;
	public final Vector3d anchorA;
	public final Vector3d anchorB;

	public Constraint(RigidBody a, RigidBody b, Vector3d anchorA, Vector3d anchorB) {
		this.bodyA = a;
		this.bodyB = b;
		this.anchorA = anchorA;
		this.anchorB = anchorB;
	}

	/** Extra bodies this constraint owns, such as rope joints. The world must integrate them. */
	public List<RigidBody> helpers() {
		return List.of();
	}

	public abstract void apply(double dt);

	/** True when the body can be pushed by a constraint. */
	protected static boolean movable(RigidBody b) {
		return b != null && !b.kinematic && b.mass > 0.0;
	}

	/** Inverse effective mass of {@code b} at {@code at} along {@code dir}, or 0 when it cannot move. */
	protected static double inverseEffectiveMass(RigidBody b, Vector3d at, Vector3d dir) {
		if (!movable(b)) {
			return 0.0;
		}
		double m = b.effectiveMass(at.x, at.y, at.z, dir.x, dir.y, dir.z);
		return m > 0.0 ? 1.0 / m : 0.0;
	}

	/** Relative velocity of the two anchors along {@code dir}, positive when they drift apart. */
	protected static double closingVelocity(RigidBody a, Vector3d atA, RigidBody b, Vector3d atB, Vector3d dir) {
		Vector3d va = a.velocityAt(atA.x, atA.y, atA.z, new Vector3d());
		Vector3d vb = b.velocityAt(atB.x, atB.y, atB.z, new Vector3d());
		return (vb.x - va.x) * dir.x + (vb.y - va.y) * dir.y + (vb.z - va.z) * dir.z;
	}

	/** World-space position of an anchor. */
	protected static Vector3d worldAnchor(RigidBody b, Vector3d anchor) {
		return b.toWorld(anchor.x, anchor.y, anchor.z, new Vector3d());
	}
}
