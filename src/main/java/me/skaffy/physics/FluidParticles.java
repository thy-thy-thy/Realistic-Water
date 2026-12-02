package me.skaffy.physics;

import java.util.Arrays;

/**
 * Particle fluid using position-based dynamics: particles are moved by a density constraint rather
 * than integrated pressure forces, which stays stable at the short substeps this world uses.
 *
 * <p>Neighbours are found with a rebuilt grid every step. Density uses the {@code (1 - r/R)^2}
 * kernel, pressure is proportional to how far a particle sits above the rest density, and an
 * always-positive "near" term stops particles from stacking on one another. Viscosity smooths
 * relative velocity between neighbours. Particles are pushed out of voxel geometry and dropped when
 * they land inside real voxel water, since they have merged into it.
 *
 * <p>Nothing here references Minecraft or JOML, so the solver can be run on its own.
 */
public final class FluidParticles {
	/** Which fluid the particle looks like; matches the voxel fluid it came from. */
	public static final int WATER = 0;
	public static final int LAVA = 1;

	/** The world particles collide with and merge into. */
	public interface Field {
		/** Axis-aligned boxes in the block at {@code x/y/z} in world space; empty means nothing solid. */
		double[][] boxes(int x, int y, int z);

		/** Whether voxel fluid covers this point. Particles inside it are absorbed. */
		boolean fluidAt(double x, double y, double z);

		/** Voxel flow velocity at the block, written into {@code out}; false means still water. */
		boolean flow(double x, double y, double z, double[] out);
	}

	/** Pushes particles out of rigid bodies; the caller takes their momentum back. */
	public interface BodyTouch {
		/**
		 * {@code px/py/pz} is where particle {@code index} sits after prediction. Write the correction
		 * into {@code out} in world units, or leave {@code out} zero when the particle is free.
		 */
		void touch(int index, double px, double py, double pz, double[] out);
	}

	private static final double[][] PUSH_DIRS = {{0, 1, 0}, {1, 0, 0}, {-1, 0, 0}, {0, 0, 1}, {0, 0, -1}, {0, -1, 0}};
	/** Marks a free slot in the neighbour grid; no real cell coordinate is this small. */
	private static final int EMPTY_CELL = Integer.MIN_VALUE;
	/** How far past a surface a resolved particle is placed, so it is not caught inside next step. */
	private static final double CONTACT_SKIN = 1.0e-3;

	private double[] px = new double[0];
	private double[] py = new double[0];
	private double[] pz = new double[0];
	private double[] vx = new double[0];
	private double[] vy = new double[0];
	private double[] vz = new double[0];
	private double[] qx = new double[0];
	private double[] qy = new double[0];
	private double[] qz = new double[0];
	private double[] density = new double[0];
	private double[] near = new double[0];
	private double[] pressure = new double[0];
	private double[] nearPressure = new double[0];
	private double[] age = new double[0];
	private double[] contactX = new double[0];
	private double[] contactY = new double[0];
	private double[] contactZ = new double[0];
	private int[] cellX = new int[0];
	private int[] cellY = new int[0];
	private int[] cellZ = new int[0];
	private byte[] kind = new byte[0];

	private int[] pairA = new int[0];
	private int[] pairB = new int[0];
	private double[] pairDX = new double[0];
	private double[] pairDY = new double[0];
	private double[] pairDZ = new double[0];
	private double[] pairW = new double[0];
	private int pairCount;

	private int tableSize = 1024;
	private int tableMask = 1023;
	private int[] gridX = new int[this.tableSize];
	private int[] gridY = new int[this.tableSize];
	private int[] gridZ = new int[this.tableSize];
	private int[] counts = new int[this.tableSize];
	private int[] starts = new int[this.tableSize];
	private int[] cursor = new int[this.tableSize];
	private int[] order = new int[0];

	private double boundMinX = -1.0e7;
	private double boundMinY = -1.0e7;
	private double boundMinZ = -1.0e7;
	private double boundMaxX = 1.0e7;
	private double boundMaxY = 1.0e7;
	private double boundMaxZ = 1.0e7;
	private final double restDensity;
	private int count;

	public FluidParticles() {
		this.restDensity = computeRestDensity(FluidConfig.SPACING, FluidConfig.RADIUS);
		Arrays.fill(this.gridX, EMPTY_CELL);
	}

	/**
	 * Density a perfectly still fluid would have: the kernel summed over a lattice at {@code spacing}
	 * inside {@code radius}, including the particle itself. Deriving it keeps stiffness honest instead
	 * of hard-coding a magic number.
	 */
	private static double computeRestDensity(double spacing, double radius) {
		double sum = 1.0;
		int reach = (int) Math.ceil(radius / spacing);
		for (int dx = -reach; dx <= reach; dx++) {
			for (int dy = -reach; dy <= reach; dy++) {
				for (int dz = -reach; dz <= reach; dz++) {
					if (dx == 0 && dy == 0 && dz == 0) {
						continue;
					}
					double r = Math.sqrt(dx * dx + dy * dy + dz * dz) * spacing;
					if (r >= radius) {
						continue;
					}
					double falloff = 1.0 - r / radius;
					sum += falloff * falloff;
				}
			}
		}
		return sum;
	}

	public int count() {
		return this.count;
	}

	public boolean isEmpty() {
		return this.count == 0;
	}

	public double restDensity() {
		return this.restDensity;
	}

	/** Live particles are kept inside this box; anything outside it is dropped. */
	public void setBounds(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
		this.boundMinX = minX;
		this.boundMinY = minY;
		this.boundMinZ = minZ;
		this.boundMaxX = maxX;
		this.boundMaxY = maxY;
		this.boundMaxZ = maxZ;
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

	public double vx(int i) {
		return this.vx[i];
	}

	public double vy(int i) {
		return this.vy[i];
	}

	public double vz(int i) {
		return this.vz[i];
	}

	public double age(int i) {
		return this.age[i];
	}

	/** Kernel density of particle {@code i} from the last step; compare with {@link #restDensity()}. */
	public double density(int i) {
		return this.density[i];
	}

	/** {@link #WATER} or {@link #LAVA} for particle {@code i}; the renderer colours particles by it. */
	public int kind(int i) {
		return this.kind[i];
	}

	/** Add one water particle. Returns false when the budget is full. */
	public boolean spawn(double x, double y, double z, double vx, double vy, double vz) {
		return this.spawn(x, y, z, vx, vy, vz, WATER);
	}

	/** Add one particle of {@code kind}. Returns false when the budget is full. */
	public boolean spawn(double x, double y, double z, double vx, double vy, double vz, int kind) {
		if (this.count >= FluidConfig.MAX_PARTICLES) {
			return false;
		}
		if (this.count == this.px.length) {
			this.grow(Math.max(64, this.count * 2));
		}
		int i = this.count++;
		this.px[i] = x;
		this.py[i] = y;
		this.pz[i] = z;
		this.vx[i] = vx;
		this.vy[i] = vy;
		this.vz[i] = vz;
		this.age[i] = 0.0;
		this.kind[i] = (byte) kind;
		return true;
	}

	/**
	 * Throw a water splash around {@code x/y/z}: particles spread over a small sphere and fly outward,
	 * biased upward. Solids are skipped so a splash against a wall never starts inside the wall.
	 */
	public int spawnSplash(Field field, double x, double y, double z, int wanted, double speed) {
		return this.spawnSplash(field, x, y, z, wanted, speed, WATER);
	}

	/** Splash of {@code kind}; see {@link #spawnSplash(Field, double, double, double, int, double)}. */
	public int spawnSplash(Field field, double x, double y, double z, int wanted, double speed, int kind) {
		int placed = 0;
		double spread = FluidConfig.SPACING * 1.6;
		for (int n = 0; n < wanted && placed < wanted; n++) {
			double angle = n * 2.399963;
			double level = 1.0 - (n % 5) * 0.35;
			double dx = Math.cos(angle) * spread;
			double dy = level * spread;
			double dz = Math.sin(angle) * spread;
			double tx = x + dx;
			double ty = y + dy;
			double tz = z + dz;
			if (field != null && insideSolid(field, tx, ty, tz)) {
				continue;
			}
			double away = Math.sqrt(dx * dx + dy * dy + dz * dz);
			if (away <= 1.0e-4) {
				continue;
			}
			double kick = speed * 0.4;
			if (!this.spawn(tx, ty, tz, dx / away * kick, dy / away * kick + speed * 0.25, dz / away * kick, kind)) {
				break;
			}
			placed++;
		}
		return placed;
	}

	private static boolean insideSolid(Field field, double x, double y, double z) {
		double[][] boxes = field.boxes((int) Math.floor(x), (int) Math.floor(y), (int) Math.floor(z));
		if (boxes == null) {
			return false;
		}
		for (double[] box : boxes) {
			if (x > box[0] && x < box[3] && y > box[1] && y < box[4] && z > box[2] && z < box[5]) {
				return true;
			}
		}
		return false;
	}

	/** Drop particle {@code i} by swapping the last one into its slot. */
	public void remove(int i) {
		if (i < 0 || i >= this.count) {
			return;
		}
		int last = --this.count;
		if (i != last) {
			this.px[i] = this.px[last];
			this.py[i] = this.py[last];
			this.pz[i] = this.pz[last];
			this.vx[i] = this.vx[last];
			this.vy[i] = this.vy[last];
			this.vz[i] = this.vz[last];
			this.age[i] = this.age[last];
			this.kind[i] = this.kind[last];
		}
	}

	public void clear() {
		this.count = 0;
	}

	private void grow(int capacity) {
		this.px = Arrays.copyOf(this.px, capacity);
		this.py = Arrays.copyOf(this.py, capacity);
		this.pz = Arrays.copyOf(this.pz, capacity);
		this.vx = Arrays.copyOf(this.vx, capacity);
		this.vy = Arrays.copyOf(this.vy, capacity);
		this.vz = Arrays.copyOf(this.vz, capacity);
		this.qx = Arrays.copyOf(this.qx, capacity);
		this.qy = Arrays.copyOf(this.qy, capacity);
		this.qz = Arrays.copyOf(this.qz, capacity);
		this.density = Arrays.copyOf(this.density, capacity);
		this.near = Arrays.copyOf(this.near, capacity);
		this.pressure = Arrays.copyOf(this.pressure, capacity);
		this.nearPressure = Arrays.copyOf(this.nearPressure, capacity);
		this.age = Arrays.copyOf(this.age, capacity);
		this.contactX = Arrays.copyOf(this.contactX, capacity);
		this.contactY = Arrays.copyOf(this.contactY, capacity);
		this.contactZ = Arrays.copyOf(this.contactZ, capacity);
		this.cellX = Arrays.copyOf(this.cellX, capacity);
		this.cellY = Arrays.copyOf(this.cellY, capacity);
		this.cellZ = Arrays.copyOf(this.cellZ, capacity);
		this.kind = Arrays.copyOf(this.kind, capacity);
		this.order = new int[capacity];
	}

	private void growPairs(int capacity) {
		this.pairA = Arrays.copyOf(this.pairA, capacity);
		this.pairB = Arrays.copyOf(this.pairB, capacity);
		this.pairDX = Arrays.copyOf(this.pairDX, capacity);
		this.pairDY = Arrays.copyOf(this.pairDY, capacity);
		this.pairDZ = Arrays.copyOf(this.pairDZ, capacity);
		this.pairW = Arrays.copyOf(this.pairW, capacity);
	}

	private void resizeTable(int size) {
		this.tableSize = size;
		this.tableMask = size - 1;
		this.gridX = new int[size];
		this.gridY = new int[size];
		this.gridZ = new int[size];
		this.counts = new int[size];
		this.starts = new int[size];
		this.cursor = new int[size];
		Arrays.fill(this.gridX, EMPTY_CELL);
	}

	/**
	 * Hash of a cell coordinate. The three axes cannot be packed into one long without collisions at
	 * world-scale coordinates (a cell is 0.9 blocks, so cell coordinates reach past 2^24 in every
	 * axis), so the slot stores the triple itself and compares it exactly.
	 */
	private static int hash(int x, int y, int z) {
		long h = (long) x * 0x7A358396134D5L + (long) y * 0x9E3779B97F4A7C15L + (long) z * 0xC2B2AE3D27D4EB4FL;
		h ^= h >>> 33;
		h *= 0xff51afd7ed558ccdL;
		return (int) (h ^ (h >>> 32));
	}

	/** Open-addressed slot for a cell, inserting it when missing. */
	private int slotOf(int x, int y, int z) {
		int s = hash(x, y, z) & this.tableMask;
		while (this.gridX[s] != EMPTY_CELL && (this.gridX[s] != x || this.gridY[s] != y || this.gridZ[s] != z)) {
			s = (s + 1) & this.tableMask;
		}
		if (this.gridX[s] == EMPTY_CELL) {
			this.gridX[s] = x;
			this.gridY[s] = y;
			this.gridZ[s] = z;
			this.counts[s] = 0;
		}
		return s;
	}

	/** Slot for a cell that may not exist; -1 when nothing is in it. */
	private int existingSlot(int x, int y, int z) {
		int s = hash(x, y, z) & this.tableMask;
		while (this.gridX[s] != EMPTY_CELL) {
			if (this.gridX[s] == x && this.gridY[s] == y && this.gridZ[s] == z) {
				return s;
			}
			s = (s + 1) & this.tableMask;
		}
		return -1;
	}

	/**
	 * Advance the fluid one substep. {@code bodies} may be null when nothing rigid can be pushed.
	 */
	public void step(Field field, BodyTouch bodies, double dt, double gravity) {
		if (this.count == 0) {
			return;
		}
		double[] current = new double[3];
		for (int i = 0; i < this.count; i++) {
			this.vy[i] -= gravity * dt;
			if (field != null && field.flow((int) Math.floor(this.px[i]), (int) Math.floor(this.py[i]),
				(int) Math.floor(this.pz[i]), current)) {
				this.vx[i] += current[0] * dt;
				this.vy[i] += current[1] * dt;
				this.vz[i] += current[2] * dt;
			}
			this.qx[i] = this.px[i] + this.vx[i] * dt;
			this.qy[i] = this.py[i] + this.vy[i] * dt;
			this.qz[i] = this.pz[i] + this.vz[i] * dt;
		}
		this.buildGrid();
		this.findPairs();
		this.applyViscosity(dt);
		this.relax(dt);
		if (field != null) {
			this.collideVoxels(field);
		}
		if (bodies != null) {
			double[] out = new double[3];
			for (int i = 0; i < this.count; i++) {
				out[0] = 0.0;
				out[1] = 0.0;
				out[2] = 0.0;
				bodies.touch(i, this.qx[i], this.qy[i], this.qz[i], out);
				this.qx[i] += out[0];
				this.qy[i] += out[1];
				this.qz[i] += out[2];
			}
		}
		for (int i = this.count - 1; i >= 0; i--) {
			if (field != null && field.fluidAt(this.qx[i], this.qy[i], this.qz[i])) {
				this.remove(i);
				continue;
			}
			if (this.age[i] > FluidConfig.LIFETIME
				|| this.qx[i] < this.boundMinX || this.qx[i] > this.boundMaxX
				|| this.qy[i] < this.boundMinY || this.qy[i] > this.boundMaxY
				|| this.qz[i] < this.boundMinZ || this.qz[i] > this.boundMaxZ) {
				this.remove(i);
				continue;
			}
			double nx = this.contactX[i];
			double ny = this.contactY[i];
			double nz = this.contactZ[i];
			double nvx = (this.qx[i] - this.px[i]) / dt;
			double nvy = (this.qy[i] - this.py[i]) / dt;
			double nvz = (this.qz[i] - this.pz[i]) / dt;
			if (nx != 0.0 || ny != 0.0 || nz != 0.0) {
				// A contact correction is a position fix, not an impulse: keep the slide, drop the
				// motion into the surface. Without this, being pushed out of a wall stores speed and
				// particles rocket off at many blocks per second.
				double into = nvx * nx + nvy * ny + nvz * nz;
				if (into < 0.0) {
					nvx -= into * nx;
					nvy -= into * ny;
					nvz -= into * nz;
				}
			}
			this.vx[i] = nvx * FluidConfig.DAMPING;
			this.vy[i] = nvy * FluidConfig.DAMPING;
			this.vz[i] = nvz * FluidConfig.DAMPING;
			this.px[i] = this.qx[i];
			this.py[i] = this.qy[i];
			this.pz[i] = this.qz[i];
			this.age[i] += dt;
		}
	}

	/** Bucket every particle into its grid cell and lay them out consecutively. */
	private void buildGrid() {
		if (this.count > this.tableSize / 2) {
			this.resizeTable(Math.max(1024, this.count * 4));
		}
		Arrays.fill(this.gridX, EMPTY_CELL);
		Arrays.fill(this.counts, 0);
		for (int i = 0; i < this.count; i++) {
			this.cellX[i] = (int) Math.floor(this.qx[i] / FluidConfig.RADIUS);
			this.cellY[i] = (int) Math.floor(this.qy[i] / FluidConfig.RADIUS);
			this.cellZ[i] = (int) Math.floor(this.qz[i] / FluidConfig.RADIUS);
			this.counts[this.slotOf(this.cellX[i], this.cellY[i], this.cellZ[i])]++;
		}
		int total = 0;
		for (int s = 0; s < this.tableSize; s++) {
			this.starts[s] = total;
			this.cursor[s] = total;
			total += this.counts[s];
		}
		if (this.order.length < this.count) {
			this.order = new int[this.count];
		}
		for (int i = 0; i < this.count; i++) {
			int s = this.slotOf(this.cellX[i], this.cellY[i], this.cellZ[i]);
			this.order[this.cursor[s]++] = i;
		}
	}

	/** Collect neighbour pairs, keeping each unordered pair once. */
	private void findPairs() {
		this.pairCount = 0;
		if (this.pairA.length < FluidConfig.MAX_PAIRS) {
			this.growPairs(FluidConfig.MAX_PAIRS);
		}
		double radius = FluidConfig.RADIUS;
		double radiusSqr = radius * radius;
		for (int i = 0; i < this.count; i++) {
			for (int dx = -1; dx <= 1; dx++) {
				for (int dy = -1; dy <= 1; dy++) {
					for (int dz = -1; dz <= 1; dz++) {
						int s = this.existingSlot(this.cellX[i] + dx, this.cellY[i] + dy, this.cellZ[i] + dz);
						if (s < 0) {
							continue;
						}
						for (int at = this.starts[s]; at < this.starts[s] + this.counts[s]; at++) {
							int j = this.order[at];
							if (j <= i || this.pairCount >= FluidConfig.MAX_PAIRS) {
								continue;
							}
							double dxw = this.qx[j] - this.qx[i];
							double dyw = this.qy[j] - this.qy[i];
							double dzw = this.qz[j] - this.qz[i];
							double distSqr = dxw * dxw + dyw * dyw + dzw * dzw;
							if (distSqr >= radiusSqr || distSqr < 1.0e-8) {
								continue;
							}
							double dist = Math.sqrt(distSqr);
							int p = this.pairCount++;
							this.pairA[p] = i;
							this.pairB[p] = j;
							this.pairDX[p] = dxw / dist;
							this.pairDY[p] = dyw / dist;
							this.pairDZ[p] = dzw / dist;
							double falloff = 1.0 - dist / radius;
							this.pairW[p] = falloff * falloff;
						}
					}
				}
			}
		}
	}

	/**
	 * Smooth relative velocity along each neighbour pair, so the fluid does not splash wildly.
	 * Positions were already predicted from the old velocities, so the same impulse is folded into
	 * the predicted positions as well; that is equivalent to damping before prediction.
	 */
	private void applyViscosity(double dt) {
		for (int p = 0; p < this.pairCount; p++) {
			int a = this.pairA[p];
			int b = this.pairB[p];
			double along = (this.vx[b] - this.vx[a]) * this.pairDX[p]
				+ (this.vy[b] - this.vy[a]) * this.pairDY[p]
				+ (this.vz[b] - this.vz[a]) * this.pairDZ[p];
			if (along <= 0.0) {
				continue;
			}
			double impulse = dt * (FluidConfig.VISCOSITY_LINEAR * along + FluidConfig.VISCOSITY_QUADRATIC * along * along)
				* this.pairW[p];
			if (impulse > along) {
				impulse = along;
			}
			double half = impulse * 0.5;
			this.vx[a] += half * this.pairDX[p];
			this.vy[a] += half * this.pairDY[p];
			this.vz[a] += half * this.pairDZ[p];
			this.vx[b] -= half * this.pairDX[p];
			this.vy[b] -= half * this.pairDY[p];
			this.vz[b] -= half * this.pairDZ[p];
			double shift = half * dt;
			this.qx[a] += shift * this.pairDX[p];
			this.qy[a] += shift * this.pairDY[p];
			this.qz[a] += shift * this.pairDZ[p];
			this.qx[b] -= shift * this.pairDX[p];
			this.qy[b] -= shift * this.pairDY[p];
			this.qz[b] -= shift * this.pairDZ[p];
		}
	}

	/** Double density relaxation: push particles apart until the density matches the rest density. */
	private void relax(double dt) {
		double radius = FluidConfig.RADIUS;
		for (int i = 0; i < this.count; i++) {
			this.density[i] = 1.0;
			this.near[i] = 1.0;
		}
		for (int p = 0; p < this.pairCount; p++) {
			double w = this.pairW[p];
			this.density[this.pairA[p]] += w;
			this.density[this.pairB[p]] += w;
			this.near[this.pairA[p]] += w * w;
			this.near[this.pairB[p]] += w * w;
		}
		for (int i = 0; i < this.count; i++) {
			double error = this.density[i] - this.restDensity;
			// Only compression pushes: a free droplet sits below the rest density and must not be
			// squeezed into a ball by negative pressure.
			this.pressure[i] = error > 0.0 ? FluidConfig.STIFFNESS * error : 0.0;
			this.nearPressure[i] = FluidConfig.NEAR_STIFFNESS * this.near[i];
		}
		double step = dt * dt * 2.0 / radius;
		for (int p = 0; p < this.pairCount; p++) {
			int a = this.pairA[p];
			int b = this.pairB[p];
			double w = this.pairW[p];
			double push = step * ((this.pressure[a] + this.pressure[b]) * w
				+ (this.nearPressure[a] + this.nearPressure[b]) * w * w);
			if (push > FluidConfig.MAX_PUSH) {
				push = FluidConfig.MAX_PUSH;
			} else if (push < -FluidConfig.MAX_PUSH) {
				push = -FluidConfig.MAX_PUSH;
			}
			this.qx[a] -= push * this.pairDX[p];
			this.qy[a] -= push * this.pairDY[p];
			this.qz[a] -= push * this.pairDZ[p];
			this.qx[b] += push * this.pairDX[p];
			this.qy[b] += push * this.pairDY[p];
			this.qz[b] += push * this.pairDZ[p];
		}
	}

	/**
	 * Push predicted positions out of voxel geometry. Always resolving the single shallowest face is
	 * not enough in a voxel grid: the exit lands in the neighbouring solid cell, the particle ends up
	 * pinned on the face between two rocks and free-falls through the terrain. So each push is tested
	 * against the geometry it lands in, and the next shallowest face is tried instead.
	 */
	private void collideVoxels(Field field) {
		double[] pen = new double[6];
		for (int i = 0; i < this.count; i++) {
			this.contactX[i] = 0.0;
			this.contactY[i] = 0.0;
			this.contactZ[i] = 0.0;
			for (int iteration = 0; iteration < 4; iteration++) {
				double x = this.qx[i];
				double y = this.qy[i];
				double z = this.qz[i];
				double[] box = containingBox(field, x, y, z);
				if (box == null) {
					break;
				}
				pen[0] = box[4] - y;
				pen[1] = box[3] - x;
				pen[2] = x - box[0];
				pen[3] = box[5] - z;
				pen[4] = z - box[2];
				pen[5] = y - box[1];
				int resolved = -1;
				for (int attempt = 0; attempt < 6; attempt++) {
					int face = shallowest(pen, attempt);
					double push = pen[face] + CONTACT_SKIN;
					if (!containsSolid(field, x + PUSH_DIRS[face][0] * push, y + PUSH_DIRS[face][1] * push,
						z + PUSH_DIRS[face][2] * push)) {
						resolved = face;
						break;
					}
				}
				if (resolved < 0) {
					int open = openNeighbour(field, x, y, z);
					if (open < 0) {
						// Walled in on every side: a sealed corner. Do not move, or the particle
						// ratchets out of the terrain one cell per step and flies away.
						this.qx[i] = this.px[i];
						this.qy[i] = this.py[i];
						this.qz[i] = this.pz[i];
						this.contactX[i] = 0.0;
						this.contactY[i] = 0.0;
						this.contactZ[i] = 0.0;
						break;
					}
					this.qx[i] = Math.floor(x) + PUSH_DIRS[open][0] + 0.5;
					this.qy[i] = Math.floor(y) + PUSH_DIRS[open][1] + 0.5;
					this.qz[i] = Math.floor(z) + PUSH_DIRS[open][2] + 0.5;
					this.contactX[i] = PUSH_DIRS[open][0];
					this.contactY[i] = PUSH_DIRS[open][1];
					this.contactZ[i] = PUSH_DIRS[open][2];
					break;
				}
				this.qx[i] += PUSH_DIRS[resolved][0] * (pen[resolved] + CONTACT_SKIN);
				this.qy[i] += PUSH_DIRS[resolved][1] * (pen[resolved] + CONTACT_SKIN);
				this.qz[i] += PUSH_DIRS[resolved][2] * (pen[resolved] + CONTACT_SKIN);
				this.contactX[i] = PUSH_DIRS[resolved][0];
				this.contactY[i] = PUSH_DIRS[resolved][1];
				this.contactZ[i] = PUSH_DIRS[resolved][2];
			}
		}
	}

	/** The voxel box the point is inside, or null when the point is in open space. */
	private static double[] containingBox(Field field, double x, double y, double z) {
		double[][] boxes = field.boxes((int) Math.floor(x), (int) Math.floor(y), (int) Math.floor(z));
		if (boxes == null) {
			return null;
		}
		for (double[] box : boxes) {
			if (x > box[0] && x < box[3] && y > box[1] && y < box[4] && z > box[2] && z < box[5]) {
				return box;
			}
		}
		return null;
	}

	private static boolean containsSolid(Field field, double x, double y, double z) {
		return containingBox(field, x, y, z) != null;
	}

	/**
	 * Face direction whose neighbouring cell is empty, preferring up. Used to evacuate a particle that
	 * terrain swallowed; -1 when the particle is enclosed on all sides.
	 */
	private static int openNeighbour(Field field, double x, double y, double z) {
		int cellX = (int) Math.floor(x);
		int cellY = (int) Math.floor(y);
		int cellZ = (int) Math.floor(z);
		for (int face = 0; face < 6; face++) {
			int nx = cellX + (int) PUSH_DIRS[face][0];
			int ny = cellY + (int) PUSH_DIRS[face][1];
			int nz = cellZ + (int) PUSH_DIRS[face][2];
			double[][] boxes = field.boxes(nx, ny, nz);
			if (boxes == null || boxes.length == 0) {
				return face;
			}
			boolean clear = true;
			for (double[] box : boxes) {
				if (nx + 0.5 > box[0] && nx + 0.5 < box[3] && ny + 0.5 > box[1] && ny + 0.5 < box[4]
					&& nz + 0.5 > box[2] && nz + 0.5 < box[5]) {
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

	/** The face with the nth smallest penetration; 0 is the way out that costs the least. */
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
		return best < 0 ? 0 : best;
	}

	/**
	 * Write the indices of particles inside {@code minX..maxZ} into {@code out} and return how many.
	 * Used by the rigid-body pass, which only needs particles near a body it is already solving.
	 */
	public int gather(double minX, double minY, double minZ, double maxX, double maxY, double maxZ, int[] out) {
		int found = 0;
		double step = FluidConfig.RADIUS;
		for (int cx = (int) Math.floor(minX / step); cx <= (int) Math.ceil(maxX / step); cx++) {
			for (int cy = (int) Math.floor(minY / step); cy <= (int) Math.ceil(maxY / step); cy++) {
				for (int cz = (int) Math.floor(minZ / step); cz <= (int) Math.ceil(maxZ / step); cz++) {
					int s = this.existingSlot(cx, cy, cz);
					if (s < 0) {
						continue;
					}
					for (int at = this.starts[s]; at < this.starts[s] + this.counts[s]; at++) {
						int i = this.order[at];
						if (this.px[i] >= minX && this.px[i] <= maxX && this.py[i] >= minY && this.py[i] <= maxY
							&& this.pz[i] >= minZ && this.pz[i] <= maxZ && found < out.length) {
							out[found++] = i;
						}
					}
				}
			}
		}
		return found;
	}

	/** Neighbour count of particle {@code i}, useful for spotting a bad radius choice. */
	public int neighbours(int i) {
		int found = 0;
		for (int p = 0; p < this.pairCount; p++) {
			if (this.pairA[p] == i || this.pairB[p] == i) {
				found++;
			}
		}
		return found;
	}
}
