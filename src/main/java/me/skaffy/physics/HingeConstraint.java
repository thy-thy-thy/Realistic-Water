package me.skaffy.physics;

import org.joml.Vector3d;

/**
 * A hinge: the two anchors stay together and the hinge axes stay aligned, so the bodies
 * swing around that axis. Set {@code freeSpin} to false to weld the swing shut.
 */
public class HingeConstraint extends Constraint {
	public final Vector3d axisA;
	public final Vector3d axisB;
	public final double stiffness;
	public final double angularStiffness;
	public final boolean freeSpin;

	public HingeConstraint(RigidBody a, RigidBody b, Vector3d anchorA, Vector3d anchorB, Vector3d axisA, Vector3d axisB) {
		this(a, b, anchorA, anchorB, axisA, axisB, 0.5, 0.3, true);
	}

	public HingeConstraint(RigidBody a, RigidBody b, Vector3d anchorA, Vector3d anchorB, Vector3d axisA, Vector3d axisB, double stiffness,
		double angularStiffness, boolean freeSpin) {
		super(a, b, anchorA, anchorB);
		this.axisA = axisA;
		this.axisB = axisB;
		this.stiffness = stiffness;
		this.angularStiffness = angularStiffness;
		this.freeSpin = freeSpin;
	}

	@Override
	public void apply(double dt) {
		Vector3d atA = worldAnchor(this.bodyA, this.anchorA);
		Vector3d atB = worldAnchor(this.bodyB, this.anchorB);
		Vector3d delta = new Vector3d(atB).sub(atA);
		double distance = delta.length();
		double step = Math.max(dt, 1.0E-4);
		if (distance > 1.0E-6) {
			delta.div(distance);
			double compliance = inverseEffectiveMass(this.bodyA, atA, delta) + inverseEffectiveMass(this.bodyB, atB, delta);
			if (compliance > 0.0) {
				double wanted = Math.clamp(distance * this.stiffness / step, -40.0, 40.0)
					+ closingVelocity(this.bodyA, atA, this.bodyB, atB, delta) * 0.1;
				double impulse = wanted / compliance;
				this.bodyA.applyImpulse(atA.x, atA.y, atA.z, impulse * delta.x, impulse * delta.y, impulse * delta.z);
				this.bodyB.applyImpulse(atB.x, atB.y, atB.z, -impulse * delta.x, -impulse * delta.y, -impulse * delta.z);
			}
		}

		Vector3d worldAxisA = this.bodyA.dirToWorld(this.axisA.x, this.axisA.y, this.axisA.z, new Vector3d());
		Vector3d worldAxisB = this.bodyB.dirToWorld(this.axisB.x, this.axisB.y, this.axisB.z, new Vector3d());
		Vector3d misalign = new Vector3d(worldAxisA).cross(worldAxisB);
		double angle = misalign.length();
		if (angle > 1.0E-6) {
			misalign.div(Math.max(angle, 1.0E-6));
			double ka = movable(this.bodyA) ? misalign.dot(this.bodyA.angularResponse(misalign)) : 0.0;
			double kb = movable(this.bodyB) ? misalign.dot(this.bodyB.angularResponse(misalign)) : 0.0;
			double compliance = ka + kb;
			if (compliance > 0.0) {
				// Rotating B about (axisA x axisB) swings axisB toward axisA, and A the other way.
				double wanted = Math.clamp(angle * this.angularStiffness / step, -40.0, 40.0);
				double torque = wanted / compliance;
				if (movable(this.bodyA)) {
					this.bodyA.ang.sub(this.bodyA.angularResponse(misalign).mul(torque));
				}
				if (movable(this.bodyB)) {
					this.bodyB.ang.add(this.bodyB.angularResponse(misalign).mul(torque));
				}
			}
		}
		if (!this.freeSpin) {
			double spin = (this.bodyB.ang.x - this.bodyA.ang.x) * worldAxisA.x + (this.bodyB.ang.y - this.bodyA.ang.y) * worldAxisA.y
				+ (this.bodyB.ang.z - this.bodyA.ang.z) * worldAxisA.z;
			if (movable(this.bodyA)) {
				this.bodyA.ang.sub(worldAxisA.mul(spin * this.angularStiffness));
			}
			if (movable(this.bodyB)) {
				this.bodyB.ang.add(worldAxisA.mul(spin * this.angularStiffness));
			}
		}
	}
}
