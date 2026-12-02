package me.skaffy.physics;

import java.util.ArrayList;
import java.util.List;
import org.joml.Vector3d;

/**
 * A rope built from tension-only distance segments joined by light point bodies. Add it
 * with {@link PhysicsWorld#addConstraint} so the joint bodies get integrated too.
 */
public class RopeConstraint extends Constraint {
	public final List<DistanceConstraint> segments = new ArrayList<>();
	public final List<RigidBody> joints = new ArrayList<>();
	public final double totalLength;

	public RopeConstraint(RigidBody a, RigidBody b, double length, double stiffness, Vector3d anchorA, Vector3d anchorB, int segmentsCount) {
		super(a, b, anchorA, anchorB);
		this.totalLength = length;
		if (segmentsCount <= 1) {
			this.segments.add(new DistanceConstraint(a, b, length, stiffness, 0.1, anchorA, anchorB, true));
			return;
		}
		double segmentLength = length / (segmentsCount - 1);
		for (int i = 1; i < segmentsCount - 1; i++) {
			double ratio = (double) i / (segmentsCount - 1);
			Vector3d worldA = a.toWorld(anchorA.x, anchorA.y, anchorA.z, new Vector3d());
			Vector3d worldB = b.toWorld(anchorB.x, anchorB.y, anchorB.z, new Vector3d());
			RigidBody joint = PointRigidBody.create(a, worldA.lerp(worldB, (float) ratio, new Vector3d()));
			this.joints.add(joint);
		}
		for (int i = 0; i < segmentsCount - 1; i++) {
			RigidBody start = i == 0 ? a : this.joints.get(i - 1);
			RigidBody end = i == segmentsCount - 2 ? b : this.joints.get(i);
			Vector3d atStart = i == 0 ? anchorA : new Vector3d();
			Vector3d atEnd = i == segmentsCount - 2 ? anchorB : new Vector3d();
			this.segments.add(new DistanceConstraint(start, end, segmentLength, stiffness, 0.1, atStart, atEnd, true));
		}
	}

	public RopeConstraint(RigidBody a, RigidBody b, double length, double stiffness, int segmentsCount) {
		this(a, b, length, stiffness, new Vector3d(), new Vector3d(), segmentsCount);
	}

	@Override
	public List<RigidBody> helpers() {
		return this.joints;
	}

	@Override
	public void apply(double dt) {
		for (DistanceConstraint segment : this.segments) {
			segment.apply(dt);
		}
	}
}
