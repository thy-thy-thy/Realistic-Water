package me.skaffy.physics;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * A 3D soft body: a lattice of point masses linked by springs, integrated with position corrections
 * like {@link FluidParticles}. Nodes are world positions, so a squishy block can be carved straight
 * out of a shape and left wobbling in place.
 *
 * <p>Three constraints keep it believable: distance springs along the lattice axes, diagonal shear and
 * bend springs, and a shape memory that pulls nodes back toward the shape they were built with. Without
 * the shape memory a blob collapses into a puddle on the ground; with it the block squashes under a hit
 * and springs back.
 *
 * <p>No Minecraft or JOML references, so the solver can be run and tuned on its own (see
 * {@code _softtest/SoftBodyTest.java}).
 */
public final class SoftBody {
	/**
	 * Rigid bodies the lattice may be pushed out of. {@code out} is the position correction to apply and
	 * starts at zero; {@code radius} is how far the node must sit clear of the surface.
	 */
	public interface NodeTouch {
		void touch(int index, double px, double py, double pz, double radius, double[] out);
	}

	/** Face directions, paired with {@link #PEN} so face {@code f} exits along {@code EXIT[f]}. */
	private static final double[][] EXIT = {
		{0, 1, 0}, {0, -1, 0}, {1, 0, 0}, {-1, 0, 0}, {0, 0, 1}, {0, 0, -1}
	};

	private double[] px = new double[0];
	private double[] py = new double[0];
	private double[] pz = new double[0];
	private double[] vx = new double[0];
	private double[] vy = new double[0];
	private double[] vz = new double[0];
	private double[] qx = new double[0];
	private double[] qy = new double[0];
	private double[] qz = new double[0];
	private double[] contactX = new double[0];
	private double[] contactY = new double[0];
	private double[] contactZ = new double[0];
	/** The position corrections the contacts made, so they never become velocity. */
	private double[] pushX = new double[0];
	private double[] pushY = new double[0];
	private double[] pushZ = new double[0];
	private double[] invMass = new double[0];
	/** Where each node sat relative to the shape's centre, the target of the shape memory. */
	private double[] restX = new double[0];
	private double[] restY = new double[0];
	private double[] restZ = new double[0];

	private int[] springA = new int[0];
	private int[] springB = new int[0];
	private double[] restLength = new double[0];
	private double[] stiffness = new double[0];

	private int count;
	private int springCount;
	private final double spacing;
	private final double radius;
	private double mass;
	private double minX;
	private double minY;
	private double minZ;
	private double maxX;
	private double maxY;
	private double maxZ;

	private SoftBody(double spacing, double massPerNode) {
		this.spacing = spacing;
		this.radius = spacing * SoftBodyConfig.NODE_RADIUS;
		this.mass = massPerNode;
	}

	/**
	 * Carve a lattice out of world-space boxes, which are {@code [minX, minY, minZ, maxX, maxY, maxZ]}
	 * the same way {@link PhysicsView#boxes} reports them. Nodes outside every box are dropped, so a
	 * shape keeps its silhouette instead of becoming a full cube.
	 */
	public static SoftBody fromBoxes(List<double[]> boxes, double spacing, double massPerNode) {
		double loX = Double.MAX_VALUE;
		double loY = Double.MAX_VALUE;
		double loZ = Double.MAX_VALUE;
		double hiX = -Double.MAX_VALUE;
		double hiY = -Double.MAX_VALUE;
		double hiZ = -Double.MAX_VALUE;
		for (double[] box : boxes) {
			loX = Math.min(loX, box[0]);
			loY = Math.min(loY, box[1]);
			loZ = Math.min(loZ, box[2]);
			hiX = Math.max(hiX, box[3]);
			hiY = Math.max(hiY, box[4]);
			hiZ = Math.max(hiZ, box[5]);
		}
		if (boxes.isEmpty()) {
			throw new IllegalArgumentException("a soft body needs at least one box");
		}
		int ax = latticeAxis(hiX - loX, spacing);
		int ay = latticeAxis(hiY - loY, spacing);
		int az = latticeAxis(hiZ - loZ, spacing);
		SoftBody body = new SoftBody(spacing, massPerNode);
		int[] lattice = new int[ax * ay * az];
		java.util.Arrays.fill(lattice, -1);
		double[] keptX = new double[SoftBodyConfig.MAX_NODES];
		double[] keptY = new double[SoftBodyConfig.MAX_NODES];
		double[] keptZ = new double[SoftBodyConfig.MAX_NODES];
		int kept = 0;
		for (int ix = 0; ix < ax; ix++) {
			double x = loX + ix * spacing;
			for (int iy = 0; iy < ay; iy++) {
				double y = loY + iy * spacing;
				for (int iz = 0; iz < az; iz++) {
					double z = loZ + iz * spacing;
					if (kept == SoftBodyConfig.MAX_NODES) {
						break;
					}
					if (!insideAny(boxes, x, y, z)) {
						continue;
					}
					lattice[(ix * ay + iy) * az + iz] = kept;
					keptX[kept] = x;
					keptY[kept] = y;
					keptZ[kept] = z;
					kept++;
				}
			}
		}
		if (kept == 0) {
			// A shape too thin or too large to sample: one node in the middle still behaves like a blob.
			keptX[0] = (loX + hiX) * 0.5;
			keptY[0] = (loY + hiY) * 0.5;
			keptZ[0] = (loZ + hiZ) * 0.5;
			kept = 1;
		}
		body.grow(kept);
		for (int i = 0; i < kept; i++) {
			body.px[i] = keptX[i];
			body.py[i] = keptY[i];
			body.pz[i] = keptZ[i];
			body.invMass[i] = massPerNode > 0.0 ? 1.0 / massPerNode : 0.0;
		}
		body.count = kept;
		double centroidX = 0.0;
		double centroidY = 0.0;
		double centroidZ = 0.0;
		for (int i = 0; i < kept; i++) {
			centroidX += body.px[i];
			centroidY += body.py[i];
			centroidZ += body.pz[i];
		}
		centroidX /= kept;
		centroidY /= kept;
		centroidZ /= kept;
		for (int i = 0; i < kept; i++) {
			body.restX[i] = body.px[i] - centroidX;
			body.restY[i] = body.py[i] - centroidY;
			body.restZ[i] = body.pz[i] - centroidZ;
		}
		body.link(lattice, ax, ay, az);
		body.refreshBounds();
		return body;
	}

	/** How many lattice points fit along a span, capped so a huge shape stays cheap. */
	private static int latticeAxis(double span, double spacing) {
		int axis = (int) Math.ceil(span / spacing) + 1;
		return Math.max(2, Math.min(SoftBodyConfig.MAX_AXIS, axis));
	}

	private static boolean insideAny(List<double[]> boxes, double x, double y, double z) {
		for (double[] box : boxes) {
			if (x >= box[0] - 1e-6 && x <= box[3] + 1e-6 && y >= box[1] - 1e-6 && y <= box[4] + 1e-6
				&& z >= box[2] - 1e-6 && z <= box[5] + 1e-6) {
				return true;
			}
		}
		return false;
	}

	/** Structural, shear and bend springs between the lattice points that survived. */
	private void link(int[] lattice, int ax, int ay, int az) {
		for (int ix = 0; ix < ax; ix++) {
			for (int iy = 0; iy < ay; iy++) {
				for (int iz = 0; iz < az; iz++) {
					int a = lattice[(ix * ay + iy) * az + iz];
					if (a < 0) {
						continue;
					}
					for (int[] step : LINKS) {
						int nx = ix + step[0];
						int ny = iy + step[1];
						int nz = iz + step[2];
						if (nx < 0 || nx >= ax || ny < 0 || ny >= ay || nz < 0 || nz >= az) {
							continue;
						}
						int b = lattice[(nx * ay + ny) * az + nz];
						if (b < 0 || a == b) {
							continue;
						}
						this.addSpring(a, b, step[3]);
					}
				}
			}
		}
	}

	/** Offsets to link from each node, with the strength class in the fourth slot. */
	private static final int[][] LINKS = {
		{1, 0, 0, 0}, {0, 1, 0, 0}, {0, 0, 1, 0},
		{1, 1, 0, 1}, {1, -1, 0, 1}, {1, 0, 1, 1}, {1, 0, -1, 1}, {0, 1, 1, 1}, {0, 1, -1, 1},
		{2, 0, 0, 2}, {0, 2, 0, 2}, {0, 0, 2, 2}
	};

	private void addSpring(int a, int b, int kind) {
		if (this.springCount == SoftBodyConfig.MAX_SPRINGS) {
			return;
		}
		if (this.springA.length < this.springCount + 1) {
			this.growSprings(SoftBodyConfig.MAX_SPRINGS);
		}
		double k = kind == 0 ? SoftBodyConfig.STIFFNESS : kind == 1 ? SoftBodyConfig.SHEAR : SoftBodyConfig.BEND;
		this.springA[this.springCount] = a;
		this.springB[this.springCount] = b;
		double dx = this.px[b] - this.px[a];
		double dy = this.py[b] - this.py[a];
		double dz = this.pz[b] - this.pz[a];
		this.restLength[this.springCount] = Math.sqrt(dx * dx + dy * dy + dz * dz);
		this.stiffness[this.springCount] = k;
		this.springCount++;
	}

	private void grow(int nodes) {
		this.px = new double[nodes];
		this.py = new double[nodes];
		this.pz = new double[nodes];
		this.vx = new double[nodes];
		this.vy = new double[nodes];
		this.vz = new double[nodes];
		this.qx = new double[nodes];
		this.qy = new double[nodes];
		this.qz = new double[nodes];
		this.contactX = new double[nodes];
		this.contactY = new double[nodes];
		this.contactZ = new double[nodes];
		this.pushX = new double[nodes];
		this.pushY = new double[nodes];
		this.pushZ = new double[nodes];
		this.invMass = new double[nodes];
		this.restX = new double[nodes];
		this.restY = new double[nodes];
		this.restZ = new double[nodes];
	}

	private void growSprings(int springs) {
		this.springA = new int[springs];
		this.springB = new int[springs];
		this.restLength = new double[springs];
		this.stiffness = new double[springs];
	}

	public int count() {
		return this.count;
	}

	public int springs() {
		return this.springCount;
	}

	public double x(int i) {
		return this.px[i];
	}

	public double y(int i) {
		return this.py[i];
	}

	public double z(int i) {
		return this.pz[i];
	}

	public double speed(int i) {
		double vx = this.vx[i];
		double vy = this.vy[i];
		double vz = this.vz[i];
		return Math.sqrt(vx * vx + vy * vy + vz * vz);
	}

	/**
	 * Velocity of one node, so a rigid body a node is pressing against can take the momentum.
	 * This is the velocity from the last step, since contacts are resolved before it is rebuilt.
	 */
	public double velocityX(int i) {
		return this.vx[i];
	}

	public double velocityY(int i) {
		return this.vy[i];
	}

	public double velocityZ(int i) {
		return this.vz[i];
	}

	/** Splat radius a renderer should draw for one node. */
	public double nodeRadius() {
		return this.radius;
	}

	public double spacing() {
		return this.spacing;
	}

	public double totalMass() {
		double total = 0.0;
		for (int i = 0; i < this.count; i++) {
			total += this.invMass[i] > 0.0 ? 1.0 / this.invMass[i] : 0.0;
		}
		return total;
	}

	public double minX() {
		return this.minX;
	}

	public double minY() {
		return this.minY;
	}

	public double minZ() {
		return this.minZ;
	}

	public double maxX() {
		return this.maxX;
	}

	public double maxY() {
		return this.maxY;
	}

	public double maxZ() {
		return this.maxZ;
	}

	public double centerX() {
		double total = 0.0;
		for (int i = 0; i < this.count; i++) {
			total += this.px[i];
		}
		return total / this.count;
	}

	public double centerY() {
		double total = 0.0;
		for (int i = 0; i < this.count; i++) {
			total += this.py[i];
		}
		return total / this.count;
	}

	public double centerZ() {
		double total = 0.0;
		for (int i = 0; i < this.count; i++) {
			total += this.pz[i];
		}
		return total / this.count;
	}

	/** Whether the body's centre has left the region physics is tracking. */
	public boolean outside(double loX, double loY, double loZ, double hiX, double hiY, double hiZ) {
		return centerX() < loX || centerX() > hiX || centerY() < loY || centerY() > hiY
			|| centerZ() < loZ || centerZ() > hiZ;
	}

	/** The lowest node, used to pin a blob to the block it grew out of. */
	public double lowestY() {
		double lowest = Double.MAX_VALUE;
		for (int i = 0; i < this.count; i++) {
			lowest = Math.min(lowest, this.py[i]);
		}
		return lowest;
	}

	/** Freeze one node in place: it stops falling and other nodes pull against it. */
	public void pin(int i) {
		this.invMass[i] = 0.0;
	}

	public void unpin(int i) {
		this.invMass[i] = this.mass > 0.0 ? 1.0 / this.mass : 0.0;
	}

	public boolean pinned(int i) {
		return this.invMass[i] == 0.0;
	}

	/** Pin every node within {@code reach} of a point, anchoring the blob to a block or a hinge. */
	public void pinNear(double x, double y, double z, double reach) {
		double reachSqr = reach * reach;
		for (int i = 0; i < this.count; i++) {
			double dx = this.px[i] - x;
			double dy = this.py[i] - y;
			double dz = this.pz[i] - z;
			if (dx * dx + dy * dy + dz * dz <= reachSqr) {
				this.pin(i);
			}
		}
	}

	/** Shift the whole lattice, used when a shape moves without the lattice knowing. */
	public void translate(double dx, double dy, double dz) {
		for (int i = 0; i < this.count; i++) {
			this.px[i] += dx;
			this.py[i] += dy;
			this.pz[i] += dz;
		}
		this.refreshBounds();
	}

	/** Give every node the same velocity, so a blob inherits the motion of the block it burst from. */
	public void setVelocity(double vx, double vy, double vz) {
		for (int i = 0; i < this.count; i++) {
			if (this.invMass[i] == 0.0) {
				continue;
			}
			this.vx[i] = vx;
			this.vy[i] = vy;
			this.vz[i] = vz;
		}
	}

	/** Give one node velocity, the way a falling block knocks a squishy blob. */
	public void nudge(int i, double ix, double iy, double iz) {
		if (this.invMass[i] == 0.0) {
			return;
		}
		this.vx[i] += ix * this.invMass[i];
		this.vy[i] += iy * this.invMass[i];
		this.vz[i] += iz * this.invMass[i];
	}

	/** Push every node inside a sphere, sharing the impulse across them. */
	public void nudgeNear(double x, double y, double z, double reach, double ix, double iy, double iz) {
		double reachSqr = reach * reach;
		int hit = 0;
		for (int i = 0; i < this.count; i++) {
			double dx = this.px[i] - x;
			double dy = this.py[i] - y;
			double dz = this.pz[i] - z;
			if (dx * dx + dy * dy + dz * dz <= reachSqr && !this.pinned(i)) {
				hit++;
			}
		}
		if (hit == 0) {
			return;
		}
		double share = 1.0 / hit;
		for (int i = 0; i < this.count; i++) {
			double dx = this.px[i] - x;
			double dy = this.py[i] - y;
			double dz = this.pz[i] - z;
			if (dx * dx + dy * dy + dz * dz <= reachSqr) {
				this.nudge(i, ix * share, iy * share, iz * share);
			}
		}
	}

	/**
	 * Advance the lattice one step. {@code view} may be null when nothing solid can be touched, and
	 * {@code bodies} may be null when no rigid body can be pushed.
	 */
	public void step(PhysicsView view, double dt, double gravity) {
		this.step(view, null, dt, gravity);
	}

	public void step(PhysicsView view, @Nullable NodeTouch bodies, double dt, double gravity) {
		if (this.count == 0) {
			return;
		}
		for (int i = 0; i < this.count; i++) {
			this.contactX[i] = 0.0;
			this.contactY[i] = 0.0;
			this.contactZ[i] = 0.0;
			this.pushX[i] = 0.0;
			this.pushY[i] = 0.0;
			this.pushZ[i] = 0.0;
			if (this.invMass[i] == 0.0) {
				this.qx[i] = this.px[i];
				this.qy[i] = this.py[i];
				this.qz[i] = this.pz[i];
				continue;
			}
			this.vy[i] -= gravity * dt;
			// A node may not pass more than one cell in a step, or a fast blob flies through a floor.
			double dx = this.vx[i] * dt;
			double dy = this.vy[i] * dt;
			double dz = this.vz[i] * dt;
			double travel = Math.sqrt(dx * dx + dy * dy + dz * dz);
			if (travel > this.spacing) {
				double scale = this.spacing / travel;
				dx *= scale;
				dy *= scale;
				dz *= scale;
			}
			this.qx[i] = this.px[i] + dx;
			this.qy[i] = this.py[i] + dy;
			this.qz[i] = this.pz[i] + dz;
		}
		for (int iteration = 0; iteration < SoftBodyConfig.ITERATIONS; iteration++) {
			this.solveSprings();
			if (SoftBodyConfig.SHAPE_MEMORY > 0.0) {
				this.solveShape();
			}
		}
		if (view != null) {
			this.collideVoxels(view);
		}
		if (bodies != null) {
			this.collideBodies(bodies);
		}
		this.rebuildVelocity(dt);
		this.refreshBounds();
	}

	private void solveSprings() {
		double cap = SoftBodyConfig.MAX_CORRECTION * this.spacing;
		for (int s = 0; s < this.springCount; s++) {
			int a = this.springA[s];
			int b = this.springB[s];
			double invA = this.invMass[a];
			double invB = this.invMass[b];
			double sum = invA + invB;
			if (sum == 0.0) {
				continue;
			}
			double dx = this.qx[b] - this.qx[a];
			double dy = this.qy[b] - this.qy[a];
			double dz = this.qz[b] - this.qz[a];
			double length = Math.sqrt(dx * dx + dy * dy + dz * dz);
			if (length < 1e-9) {
				continue;
			}
			double amount = (length - this.restLength[s]) * this.stiffness[s] / length;
			double limit = cap / length;
			if (amount > limit) {
				amount = limit;
			} else if (amount < -limit) {
				amount = -limit;
			}
			double shiftX = dx * amount;
			double shiftY = dy * amount;
			double shiftZ = dz * amount;
			this.qx[a] += shiftX * (invA / sum);
			this.qy[a] += shiftY * (invA / sum);
			this.qz[a] += shiftZ * (invA / sum);
			this.qx[b] -= shiftX * (invB / sum);
			this.qy[b] -= shiftY * (invB / sum);
			this.qz[b] -= shiftZ * (invB / sum);
		}
	}

	/**
	 * Pull nodes back toward where they sat when the body was built, carried by the current centre.
	 * This is what makes a squashed block spring back to its shape instead of staying flat.
	 */
	private void solveShape() {
		double centroidX = 0.0;
		double centroidY = 0.0;
		double centroidZ = 0.0;
		for (int i = 0; i < this.count; i++) {
			centroidX += this.qx[i];
			centroidY += this.qy[i];
			centroidZ += this.qz[i];
		}
		centroidX /= this.count;
		centroidY /= this.count;
		centroidZ /= this.count;
		for (int i = 0; i < this.count; i++) {
			if (this.invMass[i] == 0.0) {
				continue;
			}
			double sx = (centroidX + this.restX[i] - this.qx[i]) * SoftBodyConfig.SHAPE_MEMORY;
			double sy = (centroidY + this.restY[i] - this.qy[i]) * SoftBodyConfig.SHAPE_MEMORY;
			double sz = (centroidZ + this.restZ[i] - this.qz[i]) * SoftBodyConfig.SHAPE_MEMORY;
			this.qx[i] += sx;
			this.qy[i] += sy;
			this.qz[i] += sz;
			// Restoring the shape is a drift, not momentum: a flattened blob must not gain speed from it.
			this.pushX[i] += sx;
			this.pushY[i] += sy;
			this.pushZ[i] += sz;
		}
	}

	/**
	 * Push nodes out of voxel geometry. As in {@link FluidParticles}, resolving the shallowest face is
	 * not enough in a voxel grid: the exit lands in the neighbouring solid cell, so each push is tested
	 * against the geometry it lands in and the next shallowest face is tried instead.
	 */
	private void collideVoxels(PhysicsView view) {
		double[] pen = new double[6];
		for (int i = 0; i < this.count; i++) {
			if (this.invMass[i] == 0.0) {
				continue;
			}
			for (int attempt = 0; attempt < 3; attempt++) {
				double x = this.qx[i];
				double y = this.qy[i];
				double z = this.qz[i];
				double[] box = containingBox(view, x, y, z);
				if (box == null) {
					break;
				}
				pen[0] = box[4] - y;
				pen[1] = y - box[1];
				pen[2] = box[3] - x;
				pen[3] = x - box[0];
				pen[4] = box[5] - z;
				pen[5] = z - box[2];
				int resolved = -1;
				for (int rank = 0; rank < 6; rank++) {
					int face = shallowest(pen, rank);
					double push = pen[face] + this.radius + SoftBodyConfig.CONTACT_SKIN;
					if (!containsSolid(view, x + EXIT[face][0] * push, y + EXIT[face][1] * push,
						z + EXIT[face][2] * push)) {
						resolved = face;
						break;
					}
				}
				if (resolved < 0) {
					int open = openNeighbour(view, x, y, z);
					if (open < 0) {
						// Walled in on every side: stay where it was, or the node ratchets out of terrain.
						this.qx[i] = this.px[i];
						this.qy[i] = this.py[i];
						this.qz[i] = this.pz[i];
						break;
					}
					this.qx[i] = Math.floor(x) + EXIT[open][0] + 0.5;
					this.qy[i] = Math.floor(y) + EXIT[open][1] + 0.5;
					this.qz[i] = Math.floor(z) + EXIT[open][2] + 0.5;
					this.pushX[i] += this.qx[i] - x;
					this.pushY[i] += this.qy[i] - y;
					this.pushZ[i] += this.qz[i] - z;
					this.contactX[i] = EXIT[open][0];
					this.contactY[i] = EXIT[open][1];
					this.contactZ[i] = EXIT[open][2];
					break;
				}
				double push = pen[resolved] + this.radius + SoftBodyConfig.CONTACT_SKIN;
				this.qx[i] += EXIT[resolved][0] * push;
				this.qy[i] += EXIT[resolved][1] * push;
				this.qz[i] += EXIT[resolved][2] * push;
				this.pushX[i] += EXIT[resolved][0] * push;
				this.pushY[i] += EXIT[resolved][1] * push;
				this.pushZ[i] += EXIT[resolved][2] * push;
				this.contactX[i] = EXIT[resolved][0];
				this.contactY[i] = EXIT[resolved][1];
				this.contactZ[i] = EXIT[resolved][2];
			}
		}
	}

	private static double[] containingBox(PhysicsView view, double x, double y, double z) {
		double[][] boxes = view.boxes((int) Math.floor(x), (int) Math.floor(y), (int) Math.floor(z));
		if (boxes == null) {
			return null;
		}
		for (double[] box : boxes) {
			if (x >= box[0] && x < box[3] && y >= box[1] && y < box[4] && z >= box[2] && z < box[5]) {
				return box;
			}
		}
		return null;
	}

	private static boolean containsSolid(PhysicsView view, double x, double y, double z) {
		return containingBox(view, x, y, z) != null;
	}

	/** Face direction whose neighbouring cell is empty; -1 when the node is enclosed on all sides. */
	private static int openNeighbour(PhysicsView view, double x, double y, double z) {
		int cellX = (int) Math.floor(x);
		int cellY = (int) Math.floor(y);
		int cellZ = (int) Math.floor(z);
		for (int face = 0; face < 6; face++) {
			int nx = cellX + (int) EXIT[face][0];
			int ny = cellY + (int) EXIT[face][1];
			int nz = cellZ + (int) EXIT[face][2];
			double[][] boxes = view.boxes(nx, ny, nz);
			if (boxes == null || boxes.length == 0) {
				return face;
			}
			double probeX = nx + 0.5;
			double probeY = ny + 0.5;
			double probeZ = nz + 0.5;
			boolean clear = true;
			for (double[] box : boxes) {
				if (probeX > box[0] && probeX < box[3] && probeY > box[1] && probeY < box[4]
					&& probeZ > box[2] && probeZ < box[5]) {
					clear = false;
					break;
				}
			}
			if (clear) {
				return face;
			}
		}
		return -1;
	}

	/** The face with the nth smallest penetration. */
	private static int shallowest(double[] pen, int rank) {
		int best = -1;
		for (int i = 0; i < 6; i++) {
			int smaller = 0;
			for (int j = 0; j < 6; j++) {
				if (j != i && (pen[j] < pen[i] || (pen[j] == pen[i] && j < i))) {
					smaller++;
				}
			}
			if (smaller == rank) {
				best = i;
				break;
			}
		}
		return best;
	}

	private void collideBodies(NodeTouch bodies) {
		double[] out = new double[3];
		for (int i = 0; i < this.count; i++) {
			if (this.invMass[i] == 0.0) {
				continue;
			}
			out[0] = 0.0;
			out[1] = 0.0;
			out[2] = 0.0;
			bodies.touch(i, this.qx[i], this.qy[i], this.qz[i], this.radius, out);
			double length = Math.sqrt(out[0] * out[0] + out[1] * out[1] + out[2] * out[2]);
			if (length == 0.0) {
				continue;
			}
			this.qx[i] += out[0];
			this.qy[i] += out[1];
			this.qz[i] += out[2];
			this.pushX[i] += out[0];
			this.pushY[i] += out[1];
			this.pushZ[i] += out[2];
			this.contactX[i] = out[0] / length;
			this.contactY[i] = out[1] / length;
			this.contactZ[i] = out[2] / length;
		}
	}

	/**
	 * Turn the corrected positions back into velocity. Contact corrections are position fixes, not
	 * motion, so they are subtracted before rebuilding: a resting node that was lifted clear of the
	 * floor must not read that lift as upward speed, or every bounce pumps the blob apart.
	 */
	private void rebuildVelocity(double dt) {
		for (int i = 0; i < this.count; i++) {
			if (this.invMass[i] == 0.0) {
				this.vx[i] = 0.0;
				this.vy[i] = 0.0;
				this.vz[i] = 0.0;
				continue;
			}
			double nvx = (this.qx[i] - this.px[i] - this.pushX[i]) / dt;
			double nvy = (this.qy[i] - this.py[i] - this.pushY[i]) / dt;
			double nvz = (this.qz[i] - this.pz[i] - this.pushZ[i]) / dt;
			double nx = this.contactX[i];
			double ny = this.contactY[i];
			double nz = this.contactZ[i];
			if (nx != 0.0 || ny != 0.0 || nz != 0.0) {
				double along = nvx * nx + nvy * ny + nvz * nz;
				double slideX = (nvx - along * nx) * SoftBodyConfig.SURFACE_FRICTION;
				double slideY = (nvy - along * ny) * SoftBodyConfig.SURFACE_FRICTION;
				double slideZ = (nvz - along * nz) * SoftBodyConfig.SURFACE_FRICTION;
				nvx = slideX;
				nvy = slideY;
				nvz = slideZ;
				if (along > 0.0) {
					// Only motion away from the surface survives, and only a fraction of it.
					nvx += nx * along * SoftBodyConfig.BOUNCE;
					nvy += ny * along * SoftBodyConfig.BOUNCE;
					nvz += nz * along * SoftBodyConfig.BOUNCE;
				}
			}
			nvx *= SoftBodyConfig.DAMPING;
			nvy *= SoftBodyConfig.DAMPING;
			nvz *= SoftBodyConfig.DAMPING;
			double speed = Math.sqrt(nvx * nvx + nvy * nvy + nvz * nvz);
			// Never keep speed that would move a node more than one cell in the next step: that is both
			// the anti-tunnelling limit and the ceiling that stops a squashed blob pumping itself apart.
			double limit = Math.min(SoftBodyConfig.MAX_SPEED, this.spacing / dt);
			if (speed > limit) {
				double scale = limit / speed;
				nvx *= scale;
				nvy *= scale;
				nvz *= scale;
			}
			this.vx[i] = nvx;
			this.vy[i] = nvy;
			this.vz[i] = nvz;
			this.px[i] = this.qx[i];
			this.py[i] = this.qy[i];
			this.pz[i] = this.qz[i];
		}
	}

	private void refreshBounds() {
		this.minX = Double.MAX_VALUE;
		this.minY = Double.MAX_VALUE;
		this.minZ = Double.MAX_VALUE;
		this.maxX = -Double.MAX_VALUE;
		this.maxY = -Double.MAX_VALUE;
		this.maxZ = -Double.MAX_VALUE;
		for (int i = 0; i < this.count; i++) {
			this.minX = Math.min(this.minX, this.px[i]);
			this.minY = Math.min(this.minY, this.py[i]);
			this.minZ = Math.min(this.minZ, this.pz[i]);
			this.maxX = Math.max(this.maxX, this.px[i]);
			this.maxY = Math.max(this.maxY, this.py[i]);
			this.maxZ = Math.max(this.maxZ, this.pz[i]);
		}
	}
}
