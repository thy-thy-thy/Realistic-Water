package me.skaffy.physics;

/** A 3D spring between two soft-body nodes. Same solve rules as {@link Spring}. */
public class SoftBodySpring extends Spring {
	public SoftBodySpring(SoftBodyNode n1, SoftBodyNode n2, double stiffness) {
		super(n1, n2, stiffness);
	}
}
