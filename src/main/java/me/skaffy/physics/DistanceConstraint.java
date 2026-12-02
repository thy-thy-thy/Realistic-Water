package me.skaffy.physics;

import org.joml.Vector3d;

/**
 * Keeps two anchors a fixed distance apart. Impulses are mass-aware, so a rope hung
 * from a heavy chunk pulls the chunk instead of flinging the light joint bodies.
 */
public class DistanceConstraint extends Constraint {
	public final double targetDistance;
	public final double stiffness;
	public final double damping;
	/** When true the joint only resists stretching, like a rope rather than a stick. */
	public final boolean tensionOnly;

	public DistanceConstraint(RigidBody a, RigidBody b, double targetDistance, double stiffness) {
		this(a, b, targetDistance, stiffness, 0.0, new Vector3d(), new Vector3d(), false);
	}

	public DistanceConstraint(RigidBody a, RigidBody b, double targetDistance, double stiffness, Vector3d anchorA, Vector3d anchorB) {
		this(a, b, targetDistance, stiffness, 0.0, anchorA, anchorB, false);
	}

	public DistanceConstraint(RigidBody a, RigidBody b, double targetDistance, double stiffness, double damping, Vector3d anchorA, Vector3d anchorB) {
		this(a, b, targetDistance, stiffness, damping, anchorA, anchorB, false);
	}

	public DistanceConstraint(RigidBody a, RigidBody b, double targetDistance, double stiffness, double damping, Vector3d anchorA, Vector3d anchorB,
		boolean tensionOnly) {
		super(a, b, anchorA, anchorB);
		this.targetDistance = targetDistance;
		this.stiffness = stiffness;
		this.damping = damping;
		this.tensionOnly = tensionOnly;
	}

	@Override
	public void apply(double dt) {
		Vector3d atA = worldAnchor(this.bodyA, this.anchorA);
		Vector3d atB = worldAnchor(this.bodyB, this.anchorB);
		Vector3d delta = new Vector3d(atB).sub(atA);
		double distance = delta.length();
		if (distance < 1.0E-6) {
			return;
		}
		delta.div(distance);
		double error = distance - this.targetDistance;
		if (this.tensionOnly && error <= 0.0) {
			return;
		}
		double invA = inverseEffectiveMass(this.bodyA, atA, delta);
		double invB = inverseEffectiveMass(this.bodyB, atB, delta);
		double compliance = invA + invB;
		if (compliance <= 0.0) {
			return;
		}
		// Correct the gap over the step, and damp the relative velocity along the joint.
		double wanted = Math.clamp(error * this.stiffness / Math.max(dt, 1.0E-4), -40.0, 40.0) + closingVelocity(this.bodyA, atA, this.bodyB, atB, delta)
			* this.damping;
		double impulse = wanted / compliance;
		this.bodyA.applyImpulse(atA.x, atA.y, atA.z, impulse * delta.x, impulse * delta.y, impulse * delta.z);
		this.bodyB.applyImpulse(atB.x, atB.y, atB.z, -impulse * delta.x, -impulse * delta.y, -impulse * delta.z);
	}
}
