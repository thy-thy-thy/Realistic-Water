package me.skaffy.physics;

import org.joml.Vector3d;

/**
 * A point mass in a soft body system.
 */
public class SoftBodyNode {
    public final Vector3d pos = new Vector3d();
    public final Vector3d vel = new Vector3d();
    public final Vector3d accel = new Vector3d();
    
    public double mass;
    public double invMass;
    public boolean kinematic = false;

    public SoftBodyNode(double x, double y, double z, double mass) {
        this.pos.set(x, y, z);
        this.mass = mass;
        this.invMass = mass > 0 ? 1.0 / mass : 0.0;
    }
}
