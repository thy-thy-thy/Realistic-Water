package me.skaffy.physics;

import java.util.ArrayList;
import java.util.List;
import org.joml.Vector3d;

/**
 * A 2D Cloth Simulation using Verlet Integration.
 * Designed for 8x16 grids (like banners) with structural and shear constraints.
 */
public class ClothSim {
	private final Node[][] nodes;
	private final List<Spring> springs;
	private final Vector3d worldPos;
	private final PhysicsWorld physics;
	private final double gravity = 9.81;
	private final int iterations = 10;

	private boolean sleeping = false;
	private double sleepTimer = 0.0;
	private final double sleepThreshold = 0.05;
	private final double wakeThreshold = 0.1;

	public ClothSim(Vector3d startPos) {
		this(startPos, new PhysicsWorld());
	}

	public ClothSim(Vector3d startPos, PhysicsWorld physics) {
		this.physics = physics;
		this.worldPos = startPos;
		this.nodes = new Node[16][8];
		this.springs = new ArrayList<>();

		// Initialize Nodes
		for (int i = 0; i < 16; i++) {
			for (int j = 0; j < 8; j++) {
				nodes[i][j] = new Node(startPos.x + j * 0.1, startPos.y + i * 0.1, startPos.z);
			}
		}

		// Pin the top row (i = 0)
		for (int j = 0; j < 8; j++) {
			nodes[0][j].fixed = true;
		}

		// Create Constraints
		for (int i = 0; i < 16; i++) {
			for (int j = 0; j < 8; j++) {
				// Structural constraints (horizontal and vertical)
				if (i < 15) {
					springs.add(new Spring(nodes[i][j], nodes[i + 1][j]));
				}
				if (j < 7) {
					springs.add(new Spring(nodes[i][j], nodes[i][j + 1]));
				}
				// Shear constraints (diagonals)
				if (i < 15 && j < 7) {
					springs.add(new Spring(nodes[i][j], nodes[i + 1][j + 1]));
					springs.add(new Spring(nodes[i + 1][j], nodes[i][j + 1]));
				}
			}
		}
	}

	public void update(double dt, PhysicsView view, Vector3d wind) {
		if (dt <= 0.0) return;

		double maxVel = 0;
		for (int i = 0; i < 16; i++) {
			for (int j = 0; j < 8; j++) {
				Node n = nodes[i][j];
				if (n.fixed) continue;
				double vx = (n.x - n.oldX) / dt;
				double vy = (n.y - n.oldY) / dt;
				double vz = (n.z - n.oldZ) / dt;
				maxVel = Math.max(maxVel, Math.sqrt(vx * vx + vy * vy + vz * vz));
			}
		}

		if (maxVel < sleepThreshold) {
			sleepTimer += dt;
			if (sleepTimer > 1.0) {
				sleeping = true;
			}
		} else {
			sleepTimer = 0;
		}

		if (sleeping) {
			boolean wake = false;
			// Check for velocity wake
			if (maxVel > sleepThreshold) {
				wake = true;
			} else {
				// Sample flow at a few points to check for environmental wake
				int[] checkPoints = {0, 7, 15};
				for (int p : checkPoints) {
					int bx = (int) Math.floor(nodes[p][0].x);
					int by = (int) Math.floor(nodes[p][0].y);
					int bz = (int) Math.floor(nodes[p][0].z);
					double[] flow = new double[3];
					if (view.flow(bx, by, bz, flow)) {
						double flowSpeed = Math.sqrt(flow[0]*flow[0] + flow[1]*flow[1] + flow[2]*flow[2]);
						if (flowSpeed > wakeThreshold) {
							wake = true;
							break;
						}
					}
				}
			}

			if (wake) {
				sleeping = false;
				sleepTimer = 0;
			} else {
				return; // Skip simulation
			}
		}

		// 1. Apply Forces & Verlet Integration
		for (int i = 0; i < 16; i++) {
			for (int j = 0; j < 8; j++) {
				Node n = nodes[i][j];
				if (n.fixed) continue;

				// Gravity
				double accY = gravity;
				double accX = 0;
				double accZ = 0;

				// Sample environment from PhysicsView
				int bx = (int) Math.floor(n.x);
				int by = (int) Math.floor(n.y);
				int bz = (int) Math.floor(n.z);
				
				// Sample Flow Velocity
				double[] flow = new double[3];
				if (view.flow(bx, by, bz, flow)) {
					// medium() is a bit field: low nibble = water level, next nibble = lava level (see PhysicsView).
					int medium = view.medium(bx, by, bz);
					int lava = (medium >> PhysicsView.LAVA_SHIFT) & PhysicsView.WATER_MASK;
					int water = medium & PhysicsView.WATER_MASK;
					if (lava > 0) { // Lava
						accX += flow[0] * this.physics.lavaDrag;
						accY += flow[1] * this.physics.lavaDrag;
						accZ += flow[2] * this.physics.lavaDrag;
					} else if (water > 0) { // Water
						accX += flow[0] * this.physics.waterDrag;
						accY += flow[1] * this.physics.waterDrag;
						accZ += flow[2] * this.physics.waterDrag;
						// Sideways drag
						accX += flow[0] * this.physics.sidewaysWaterDrag;
						accZ += flow[2] * this.physics.sidewaysWaterDrag;
					}
				}

				// Apply Wind
				accX += wind.x * 0.1;
				accY += wind.y * 0.1;
				accZ += wind.z * 0.1;

				// Verlet Integration
				double nextX = n.x + (n.x - n.oldX) + accX * dt * dt;
				double nextY = n.y + (n.y - n.oldY) + accY * dt * dt;
				double nextZ = n.z + (n.z - n.oldZ) + accZ * dt * dt;

				n.oldX = n.x;
				n.oldY = n.y;
				n.oldZ = n.z;
				n.x = nextX;
				n.y = nextY;
				n.z = nextZ;
			}
		}

		// 2. Constraint Solving
		for (int iter = 0; iter < iterations; iter++) {
			for (Spring s : springs) {
				double dx = s.n2.x - s.n1.x;
				double dy = s.n2.y - s.n1.y;
				double dz = s.n2.z - s.n1.z;
				double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);
				if (dist == 0) continue;
				double diff = (s.length - dist) / dist;
				
				double offsetX = dx * 0.5 * diff;
				double offsetY = dy * 0.5 * diff;
				double offsetZ = dz * 0.5 * diff;

				if (!s.n1.fixed) {
					s.n1.x -= offsetX;
					s.n1.y -= offsetY;
					s.n1.z -= offsetZ;
				}
				if (!s.n2.fixed) {
					s.n2.x += offsetX;
					s.n2.y += offsetY;
					s.n2.z += offsetZ;
				}
			}
		}
	}

	public Node[][] getNodes() {
		return nodes;
	}

	private static class Node {
		double x, y, z;
		double oldX, oldY, oldZ;
		boolean fixed;

		Node(double x, double y, double z) {
			this.x = x;
			this.y = y;
			this.z = z;
			this.oldX = x;
			this.oldY = y;
			this.oldZ = z;
		}
	}

	private static class Spring {
		Node n1, n2;
		double length;

		Spring(Node n1, Node n2) {
			this.n1 = n1;
			this.n2 = n2;
			double dx = n1.x - n2.x;
			double dy = n1.y - n2.y;
			double dz = n1.z - n2.z;
			this.length = Math.sqrt(dx * dx + dy * dy + dz * dz);
		}
	}
}
