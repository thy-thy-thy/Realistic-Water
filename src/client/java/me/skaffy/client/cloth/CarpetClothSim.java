package me.skaffy.client.cloth;

/**
 * A 16x16 node cloth simulation for a single Minecraft carpet block.
 *
 * <p>The nodes lie in the block's 16x16 pixel footprint (node spacing {@link #SPACING}) one carpet
 * thickness above the block floor ({@link #THICKNESS} = 1 vanilla pixel). Every node carries an
 * inverse mass so it can be pinned to the world without breaking the constraint solver:
 * {@code invMass = 0} means the node is fixed, {@code invMass = 1} means it is free.
 *
 * <h2>Smart pinning</h2>
 * Every step each node samples its four horizontal neighbours and the block(s) below it through the
 * {@link Env} interface. A node that is resting on a solid collision surface is pinned; a node whose
 * footprint hangs over air or water is left free so the overhang drapes (or floats) naturally. Edge
 * nodes tucked against a solid block side are anchored as well, which keeps a carpet wedged against a
 * wall or a table leg from sliding off.
 *
 * <h2>Footsteps</h2>
 * Entities (players, mobs and the mod's {@code RealisticBlockEntity}) that intersect the carpet's
 * bounding box push the nodes underneath them down and ripple them outwards, proportional to the
 * entity weight and the horizontal distance from the entity.
 *
 * <h2>Wind and water</h2>
 * Free nodes are pushed by the wind the {@link Env} reports, and submerged nodes get buoyancy plus the
 * drag/ripple of the water flow and wave velocity, so carpet edges flutter in the breeze and float on
 * flowing/realistic water.
 *
 * <p>This class is deliberately free of Minecraft imports so it can be unit tested with a synthetic
 * {@link Env}; {@code MinecraftCarpetEnv} wires it to a {@code ClientLevel}.
 */
public final class CarpetClothSim {
	/** Number of nodes per side of the carpet grid. */
	public static final int SIZE = 16;
	/** Number of nodes in the grid. */
	public static final int NODES = SIZE * SIZE;
	/** Horizontal distance between neighbouring nodes in blocks (the grid spans exactly one block). */
	public static final double SPACING = 1.0 / (SIZE - 1);
	/** Thickness of a vanilla carpet in blocks. */
	public static final double THICKNESS = 1.0 / 16.0;

	private static final double GRAVITY = 9.81;
	private static final double AIR_DAMPING = 0.985;
	private static final double WATER_DAMPING = 0.88;
	private static final int CONSTRAINT_ITERATIONS = 6;
	/** Side faces tried when cloth cannot rise out, so a push never aims into a neighbouring block. */
	private static final int[][] EXIT_FACE = {{0, -1}, {0, 1}, {2, -1}, {2, 1}};
	/** How far past a face a candidate exit must sit to count as free ground. */
	private static final double EXIT_CLEARANCE = 1.0e-3;
	/** One vanilla pixel: how far a buried node is lifted per probe while looking for the surface. */
	private static final double RISE_STEP = 1.0 / 16.0;
	/** How far above the surface a lifted node is left, so it does not touch the shape again next step. */
	private static final double RISE_SKIN = 1.0e-3;
	/** How strongly water flow/wave velocity drags submerged nodes (1/s). */
	private static final double FLOW_DRAG = 3.0;
	/** Wind acceleration per unit of wind strength (m/s^2). */
	private static final double WIND_ACCEL = 0.85;
	/** How much of gravity is cancelled while a node is underwater. */
	private static final double BUOYANCY = 0.8;
	/** Horizontal radius around an entity that affects nodes. */
	private static final double STEP_RADIUS = 0.45;
	/** Maximum downward displacement a single footstep can apply. */
	private static final double MAX_STEP_DEPTH = 0.06;
	/** Maximum outward ripple displacement a single footstep can apply. */
	private static final double MAX_STEP_RIPPLE = 0.025;
	private static final double MAX_DT = 0.05;
	private static final double EPS = 1.0e-5;

	private final double originX;
	private final double originY;
	private final double originZ;
	/** World Y of the carpet's top surface while supported. */
	private final double restY;

	private final double[] x = new double[NODES];
	private final double[] y = new double[NODES];
	private final double[] z = new double[NODES];
	private final double[] prevX = new double[NODES];
	private final double[] prevY = new double[NODES];
	private final double[] prevZ = new double[NODES];
	/** 0 = pinned to the world, 1 = free. */
	private final double[] invMass = new double[NODES];
	private final double[] normalX = new double[NODES];
	private final double[] normalY = new double[NODES];
	private final double[] normalZ = new double[NODES];

	// Per-step scratch space for footsteps.
	private final double[] pushDown = new double[NODES];
	private final double[] pushOutX = new double[NODES];
	private final double[] pushOutZ = new double[NODES];

	private long tick;

	public CarpetClothSim(double originX, double originY, double originZ) {
		this.originX = originX;
		this.originY = originY;
		this.originZ = originZ;
		this.restY = originY + THICKNESS;
		for (int gz = 0; gz < SIZE; gz++) {
			for (int gx = 0; gx < SIZE; gx++) {
				int i = index(gx, gz);
				double wx = originX + gx * SPACING;
				double wz = originZ + gz * SPACING;
				this.x[i] = this.prevX[i] = wx;
				this.y[i] = this.prevY[i] = this.restY;
				this.z[i] = this.prevZ[i] = wz;
				this.invMass[i] = 1.0;
			}
		}
		this.recomputeNormals();
	}

	/** Node index for a grid coordinate. */
	public static int index(int gx, int gz) {
		return gx + gz * SIZE;
	}

	public double originX() {
		return this.originX;
	}

	public double originY() {
		return this.originY;
	}

	public double originZ() {
		return this.originZ;
	}

	public double restY() {
		return this.restY;
	}

	public long tick() {
		return this.tick;
	}

	/** World X of a node. */
	public double x(int i) {
		return this.x[i];
	}

	/** World Y of a node. */
	public double y(int i) {
		return this.y[i];
	}

	/** World Z of a node. */
	public double z(int i) {
		return this.z[i];
	}

	/** False when the node is pinned to the world (invMass == 0). */
	public boolean isFree(int i) {
		return this.invMass[i] > 0.0;
	}

	public boolean isPinned(int i) {
		return this.invMass[i] <= 0.0;
	}

	public double nx(int i) {
		return this.normalX[i];
	}

	public double ny(int i) {
		return this.normalY[i];
	}

	public double nz(int i) {
		return this.normalZ[i];
	}

	/** Snaps every node back to the flat rest layout and clears all motion. */
	public void reset() {
		for (int gz = 0; gz < SIZE; gz++) {
			for (int gx = 0; gx < SIZE; gx++) {
				int i = index(gx, gz);
				double wx = this.originX + gx * SPACING;
				double wz = this.originZ + gz * SPACING;
				this.x[i] = this.prevX[i] = wx;
				this.y[i] = this.prevY[i] = this.restY;
				this.z[i] = this.prevZ[i] = wz;
				this.invMass[i] = 1.0;
			}
		}
		this.tick = 0;
		this.recomputeNormals();
	}

	/** Advances the simulation by {@code dt} seconds. */
	public void step(Env env, double dt) {
		if (dt <= 0.0) {
			return;
		}
		dt = Math.min(dt, MAX_DT);
		this.tick++;

		this.updatePins(env);
		this.applyFootsteps(env);

		double[] wind = new double[3];
		env.wind(this.tick, wind);
		double[] flow = new double[3];

		for (int i = 0; i < NODES; i++) {
			if (this.invMass[i] <= 0.0) {
				continue;
			}

			double velX = this.x[i] - this.prevX[i];
			double velY = this.y[i] - this.prevY[i];
			double velZ = this.z[i] - this.prevZ[i];
			this.prevX[i] = this.x[i];
			this.prevY[i] = this.y[i];
			this.prevZ[i] = this.z[i];

			double accX = 0.0;
			double accY = -GRAVITY;
			double accZ = 0.0;

			// Wind: strongest on free, dry cloth.
			double surface = env.waterSurfaceAt(this.x[i], this.z[i], this.y[i]);
			boolean submerged = !Double.isNaN(surface) && this.y[i] < surface - EPS;
			accX += wind[0] * WIND_ACCEL * (submerged ? 0.35 : 1.0);
			accY += wind[1] * WIND_ACCEL * (submerged ? 0.35 : 1.0);
			accZ += wind[2] * WIND_ACCEL * (submerged ? 0.35 : 1.0);

			double damping = AIR_DAMPING;
			if (submerged) {
				damping = WATER_DAMPING;
				accY += GRAVITY * BUOYANCY;
				// Drag towards the water's own flow/wave velocity.
				if (env.flow(this.x[i], this.y[i], this.z[i], flow)) {
					double vx = velX / dt;
					double vy = velY / dt;
					double vz = velZ / dt;
					accX -= (vx - flow[0]) * FLOW_DRAG;
					accY -= (vy - flow[1]) * FLOW_DRAG;
					accZ -= (vz - flow[2]) * FLOW_DRAG;
				}
			}

			this.x[i] = this.x[i] + velX * damping + accX * dt * dt;
			this.y[i] = this.y[i] + velY * damping + accY * dt * dt;
			this.z[i] = this.z[i] + velZ * damping + accZ * dt * dt;

			// Footstep displacement/ripple is applied as an immediate offset; the solver spreads it.
			this.x[i] += pushOutX[i];
			this.y[i] -= pushDown[i];
			this.z[i] += pushOutZ[i];
		}

		this.solveConstraints();
		this.resolveCollisions(env);
		this.recomputeNormals();
	}

	/** Runs the simulation for a number of fixed steps (handy for settling a newly placed carpet). */
	public void settle(Env env, int steps, double dt) {
		for (int i = 0; i < steps; i++) {
			this.step(env, dt);
		}
	}

	// ---------------------------------------------------------------------------------------------
	// Smart pinning
	// ---------------------------------------------------------------------------------------------

	private void updatePins(Env env) {
		for (int gz = 0; gz < SIZE; gz++) {
			for (int gx = 0; gx < SIZE; gx++) {
				int i = index(gx, gz);
				double wx = this.originX + gx * SPACING;
				double wz = this.originZ + gz * SPACING;

				// The five probes: the block(s) below plus the four horizontal neighbours.
				boolean supported = env.supportedBelow(wx, this.restY, wz);
				boolean overWater = env.waterAt(wx, this.restY - THICKNESS * 0.5, wz);
				boolean anchored = false;
				if (!supported && !overWater) {
					double reach = SPACING * 0.5 + 1.0e-3;
					anchored = (gx == 0 && env.solidAt(wx - reach, this.restY, wz))
						|| (gx == SIZE - 1 && env.solidAt(wx + reach, this.restY, wz))
						|| (gz == 0 && env.solidAt(wx, this.restY, wz - reach))
						|| (gz == SIZE - 1 && env.solidAt(wx, this.restY, wz + reach));
				}

				boolean pinned = (supported || anchored) && !overWater;
				if (pinned) {
					this.invMass[i] = 0.0;
					this.x[i] = this.prevX[i] = wx;
					this.y[i] = this.prevY[i] = this.restY;
					this.z[i] = this.prevZ[i] = wz;
				} else {
					this.invMass[i] = 1.0;
				}
			}
		}
	}

	// ---------------------------------------------------------------------------------------------
	// Player and rigid body footsteps
	// ---------------------------------------------------------------------------------------------

	private void applyFootsteps(Env env) {
		for (int i = 0; i < NODES; i++) {
			pushDown[i] = 0.0;
			pushOutX[i] = 0.0;
			pushOutZ[i] = 0.0;
		}

		double minX = this.originX - STEP_RADIUS;
		double minZ = this.originZ - STEP_RADIUS;
		double maxX = this.originX + 1.0 + STEP_RADIUS;
		double maxZ = this.originZ + 1.0 + STEP_RADIUS;
		env.entities(minX, this.originY - 0.25, minZ, maxX, this.restY + 0.75, maxZ, this::footstep);
	}

	private void footstep(double exMinX, double exMinY, double exMinZ, double exMaxX, double exMaxY, double exMaxZ,
		double weight) {
		// Ignore entities that are entirely above the carpet (jumpers) or below it.
		if (exMinY > this.restY + 0.55 || exMaxY < this.originY) {
			return;
		}
		double cx = (exMinX + exMaxX) * 0.5;
		double cz = (exMinZ + exMaxZ) * 0.5;
		double footprint = 0.5;
		for (int i = 0; i < NODES; i++) {
			if (this.invMass[i] <= 0.0) {
				continue;
			}
			double dx = this.x[i] - Math.clamp(this.x[i], exMinX - footprint, exMaxX + footprint);
			double dz = this.z[i] - Math.clamp(this.z[i], exMinZ - footprint, exMaxZ + footprint);
			double dist = Math.sqrt(dx * dx + dz * dz);
			if (dist > STEP_RADIUS) {
				continue;
			}
			double falloff = 1.0 - dist / STEP_RADIUS;
			falloff *= falloff;
			double depth = Math.min(MAX_STEP_DEPTH, 0.025 * weight) * falloff;
			this.pushDown[i] = Math.max(this.pushDown[i], depth);

			if (dist > 1.0e-4) {
				double ripple = Math.min(MAX_STEP_RIPPLE, 0.01 * weight) * falloff;
				this.pushOutX[i] += dx / dist * ripple;
				this.pushOutZ[i] += dz / dist * ripple;
			} else {
				// Standing right on the node: nudge it away from the entity centre so the grid ripples.
				this.pushOutX[i] += (this.x[i] - cx) * 0.02;
				this.pushOutZ[i] += (this.z[i] - cz) * 0.02;
			}
		}
	}

	// ---------------------------------------------------------------------------------------------
	// Constraints and collision
	// ---------------------------------------------------------------------------------------------

	private void solveConstraints() {
		double restX = SPACING;
		double restDiag = SPACING * Math.sqrt(2.0);

		for (int iteration = 0; iteration < CONSTRAINT_ITERATIONS; iteration++) {
			for (int gz = 0; gz < SIZE; gz++) {
				for (int gx = 0; gx < SIZE; gx++) {
					int a = index(gx, gz);
					if (gx + 1 < SIZE) {
						solve(a, index(gx + 1, gz), restX, 1.0);
					}
					if (gz + 1 < SIZE) {
						solve(a, index(gx, gz + 1), restX, 1.0);
					}
					if (gx + 1 < SIZE && gz + 1 < SIZE) {
						solve(a, index(gx + 1, gz + 1), restDiag, 0.5);
						solve(index(gx + 1, gz), index(gx, gz + 1), restDiag, 0.5);
					}
					// Second-order (bend) constraints stiffen the carpet so it does not fold like paper.
					if (gx + 2 < SIZE) {
						solve(a, index(gx + 2, gz), restX * 2.0, 0.2);
					}
					if (gz + 2 < SIZE) {
						solve(a, index(gx, gz + 2), restX * 2.0, 0.2);
					}
				}
			}
		}
	}

	private void solve(int a, int b, double restLength, double stiffness) {
		double wa = this.invMass[a];
		double wb = this.invMass[b];
		double total = wa + wb;
		if (total <= 0.0) {
			return;
		}
		double dx = this.x[b] - this.x[a];
		double dy = this.y[b] - this.y[a];
		double dz = this.z[b] - this.z[a];
		double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);
		if (dist < 1.0e-7) {
			return;
		}
		double diff = (dist - restLength) / dist * stiffness;
		double ka = wa / total;
		double kb = wb / total;
		this.x[a] += dx * diff * ka;
		this.y[a] += dy * diff * ka;
		this.z[a] += dz * diff * ka;
		this.x[b] -= dx * diff * kb;
		this.y[b] -= dy * diff * kb;
		this.z[b] -= dz * diff * kb;
	}

	private void resolveCollisions(Env env) {
		for (int i = 0; i < NODES; i++) {
			if (this.invMass[i] <= 0.0) {
				continue;
			}
			if (!env.solidAt(this.x[i], this.y[i], this.z[i])) {
				continue;
			}
			int bx = (int) Math.floor(this.x[i]);
			int by = (int) Math.floor(this.y[i]);
			int bz = (int) Math.floor(this.z[i]);
			double x = this.x[i];
			double y = this.y[i];
			double z = this.z[i];

			// Cloth resting against solid ground should rise back to the surface it sank through. Whole
			// cell faces get that wrong for partial shapes: the shallowest face of a slab's cell points
			// down into the block beneath it, or sideways half a cell out of the carpet, so the node
			// stays buried and shows through the floor. Rising a pixel at a time finds the real surface.
			double rise = this.findFreePointAbove(env, x, y, z);
			if (!Double.isNaN(rise)) {
				this.y[i] = rise;
				this.prevY[i] = rise;
				continue;
			}

			// Cloth that cannot rise out at all - buried under an overhang - takes the cheapest side
			// face whose exit lands on free ground, so it is never moved from one solid into another.
			double best = by + 1.0 - y;
			int axis = 1;
			int sign = 1;
			for (int f = 0; f < 6; f++) {
				int a = EXIT_FACE[f][0];
				int s = EXIT_FACE[f][1];
				if (a == 1) {
					continue;
				}
				double depth = a == 0 ? (s < 0 ? x - bx : bx + 1.0 - x) : (s < 0 ? z - bz : bz + 1.0 - z);
				if (depth >= best) {
					continue;
				}
				if (env.solidAt(x + a * s * (depth + EXIT_CLEARANCE), y + a * s * (depth + EXIT_CLEARANCE), z + a * s * (depth + EXIT_CLEARANCE))) {
					continue;
				}
				best = depth;
				axis = a;
				sign = s;
			}

			double push = best + 1.0e-3;
			switch (axis) {
				case 0 -> {
					this.x[i] += push * sign;
					this.prevX[i] = this.x[i];
				}
				case 1 -> {
					this.y[i] += push * sign;
					this.prevY[i] = this.y[i];
				}
				default -> {
					this.z[i] += push * sign;
					this.prevZ[i] = this.z[i];
				}
			}
		}
	}

	/**
	 * The first point above {@code y} that is clear of solid shapes, or NaN when nothing within one
	 * block is free. Steps are one vanilla pixel, so a node inside a slab lands just above its top.
	 */
	private static double findFreePointAbove(Env env, double x, double y, double z) {
		double limit = y + 1.0;
		for (double probe = y + RISE_STEP; probe <= limit; probe += RISE_STEP) {
			if (!env.solidAt(x, probe, z)) {
				return probe + RISE_SKIN;
			}
		}
		return Double.NaN;
	}

	private void recomputeNormals() {
		for (int gz = 0; gz < SIZE; gz++) {
			for (int gx = 0; gx < SIZE; gx++) {
				int i = index(gx, gz);
				int x0 = Math.max(0, gx - 1);
				int x1 = Math.min(SIZE - 1, gx + 1);
				int z0 = Math.max(0, gz - 1);
				int z1 = Math.min(SIZE - 1, gz + 1);
				int left = index(x0, gz);
				int right = index(x1, gz);
				int up = index(gx, z0);
				int down = index(gx, z1);

				double ux = this.x[right] - this.x[left];
				double uy = this.y[right] - this.y[left];
				double uz = this.z[right] - this.z[left];
				double vx = this.x[down] - this.x[up];
				double vy = this.y[down] - this.y[up];
				double vz = this.z[down] - this.z[up];

				double cx = uy * vz - uz * vy;
				double cy = uz * vx - ux * vz;
				double cz = ux * vy - uy * vx;
				double len = Math.sqrt(cx * cx + cy * cy + cz * cz);
				if (len > 1.0e-7) {
					this.normalX[i] = cx / len;
					this.normalY[i] = cy / len;
					this.normalZ[i] = cz / len;
				} else {
					this.normalX[i] = 0.0;
					this.normalY[i] = 1.0;
					this.normalZ[i] = 0.0;
				}
			}
		}
	}

	// ---------------------------------------------------------------------------------------------
	// World interface
	// ---------------------------------------------------------------------------------------------

	/**
	 * Everything the simulation needs to know about the world. Kept free of Minecraft types so the
	 * cloth can be tested with a synthetic environment; {@code MinecraftCarpetEnv} implements it on
	 * top of a {@code ClientLevel}.
	 */
	public interface Env {
		/** True when the point is inside a block collision shape. */
		boolean solidAt(double x, double y, double z);

		/** True when there is a collision surface at or just below the point (support to stand on). */
		boolean supportedBelow(double x, double y, double z);

		/** True when the point is inside a fluid. */
		boolean waterAt(double x, double y, double z);

		/** Surface height of the fluid column around (x, z) near y, or NaN when there is no fluid. */
		double waterSurfaceAt(double x, double z, double y);

		/** Flow/wave velocity at a point, in blocks per second. Returns false when there is no flow. */
		boolean flow(double x, double y, double z, double[] out);

		/** Wind acceleration at the given simulation tick, in blocks per second squared. */
		void wind(long tick, double[] out);

		/** Feeds every entity box intersecting the given world AABB to the visitor. */
		void entities(double minX, double minY, double minZ, double maxX, double maxY, double maxZ, EntityVisitor visitor);
	}

	/** Receives an entity's bounding box and a relative weight (player > mob > item). */
	@FunctionalInterface
	public interface EntityVisitor {
		void visit(double minX, double minY, double minZ, double maxX, double maxY, double maxZ, double weight);
	}
}
