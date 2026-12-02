package me.skaffy.physics;

import org.joml.Vector3d;

/** Holds two anchors on different bodies at the same world point while letting them rotate freely. */
public class BallAndSocketConstraint extends Constraint {
	public final double stiffness;
	public final double damping;

	public BallAndSocketConstraint(RigidBody a, RigidBody b, Vector3d anchorA, Vector3d anchorB) {
		this(a, b, anchorA, anchorB, 0.5, 0.1);
	}

	public BallAndSocketConstraint(RigidBody a, RigidBody b, Vector3d anchorA, Vector3d anchorB, double stiffness, double damping) {
		super(a, b, anchorA, anchorB);
		this.stiffness = stiffness;
		this.damping = damping;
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
		double compliance = inverseEffectiveMass(this.bodyA, atA, delta) + inverseEffectiveMass(this.bodyB, atB, delta);
		if (compliance <= 0.0) {
			return;
		}
		double wanted = Math.clamp(distance * this.stiffness / Math.max(dt, 1.0E-4), -40.0, 40.0)
			+ closingVelocity(this.bodyA, atA, this.bodyB, atB, delta) * this.damping;
		double impulse = wanted / compliance;
		this.bodyA.applyImpulse(atA.x, atA.y, atA.z, impulse * delta.x, impulse * delta.y, impulse * delta.z);
		this.bodyB.applyImpulse(atB.x, atB.y, atB.z, -impulse * delta.x, -impulse * delta.y, -impulse * delta.z);
	}
}
