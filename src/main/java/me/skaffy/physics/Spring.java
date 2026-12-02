package me.skaffy.physics;

import org.joml.Vector3d;

/**
 * A distance constraint between two nodes in a soft body.
 */
public class Spring {
    public final SoftBodyNode nodeA;
    public final SoftBodyNode nodeB;
    public final double restLength;
    public final double stiffness;

    public Spring(SoftBodyNode a, SoftBodyNode b, double stiffness) {
        this.nodeA = a;
        this.nodeB = b;
        this.stiffness = stiffness;
        this.restLength = a.pos.distance(b.pos);
    }

    public void solve() {
        Vector3d delta = new Vector3d();
        nodeB.pos.sub(nodeA.pos, delta);
        double currentLength = delta.length();
        if (currentLength < 1e-6) return;
        
        double diff = (currentLength - restLength) / currentLength;
        double scalar = diff * stiffness * 0.5;
        
        if (!nodeA.kinematic) {
            nodeA.pos.fma(scalar, delta);
        }
        if (!nodeB.kinematic) {
            nodeB.pos.fma(-scalar, delta);
        }
    }
}
