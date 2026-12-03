package me.skaffy.realistic;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import me.skaffy.net.BodyPushPayload;
import me.skaffy.net.FluidSplashPayload;
import me.skaffy.net.SoftBlobPayload;
import me.skaffy.physics.FluidConfig;
import me.skaffy.physics.FluidParticles;
import me.skaffy.physics.PhysicsView;
import me.skaffy.physics.PhysicsWorld;
import me.skaffy.physics.RigidBody;
import me.skaffy.physics.SoftBody;
import me.skaffy.physics.SoftBodyConfig;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.FenceBlock;
import net.minecraft.world.level.block.WallBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

public final class RealisticPhysics {
	private static final Map<ServerLevel, RealisticPhysics> LEVELS = new WeakHashMap<>();
	public static final int SUBSTEPS = 6;
	public static final double WALK_FORCE = 15000.0;
	public static final double SPRINT_FORCE = 25000.0;
	public static final double SNEAK_FORCE = 5000.0;
	public static final double SPRINT_SPEED = 5.6;
	public static final double PLAYER_MASS = 80.0;
	private static final double MOB_FORCE = 8000.0;

	private final ServerLevel level;
	private final PhysicsWorld world = newWorld();
	private final Map<RigidBody, RealisticBlockEntity> owners = new IdentityHashMap<>();
	private final LevelView view;
	private final Set<RigidBody.Cell> burnedOut = new LinkedHashSet<>();
	private final Map<RigidBody.Cell, RealisticBlockEntity> burnedOwner = new IdentityHashMap<>();
	private final List<Hit> hits = new ArrayList<>();
	private final FluidParticles fluid = new FluidParticles();
	private final FluidField field = new FluidField();
	private final FluidBodies bodies = new FluidBodies();
	private final double[] flowScratch = new double[3];
	private final List<Blob> blobs = new ArrayList<>();
	private final Map<RigidBody, Integer> blobAt = new IdentityHashMap<>();
	/** Splash particles fly this far from a body before they merge into the voxel water. */
	private static final double FLUID_REACH = 24.0;
	private static final double FLUID_SKIN = 0.001;
	/** Blocks scanned around each player for dripping water edges. */
	private static final int DRIP_RADIUS = 10;
	private static final int DRIP_PER_TICK = 4;
	/** Closing speed needed to burst squishy material into a soft blob. */
	private static final double JELLY_SPEED = 3.5;
	/** How long a blob lives before it drips away, in ticks. */
	private static final int JELLY_LIFE = 160;
	/** Ticks a body must wait before it bursts again. */
	private static final int JELLY_COOLDOWN = 30;
	/** Blobs kept simulating at once, so a collapsing slime wall stays cheap. */
	private static final int JELLY_MAX = 12;

	/** A squishy blob the server burst out of soft material, with the tick it appeared on. */
	private record Blob(SoftBody body, int born, byte kind) {
	}

	/** One collision the solver measured for a cell of a tracked body, replayed after the substeps. */
	private record Hit(RealisticBlockEntity entity, int x, int y, int z, double speed, double momentum, Vector3d point, Vector3d normal) {
	}

	private RealisticPhysics(ServerLevel level) {
		this.level = level;
		this.view = new LevelView(level);
	}

	public static PhysicsWorld newWorld() {
		PhysicsWorld world = new PhysicsWorld();
		world.waterDensity *= BlockMaterials.WEIGHT;
		world.lavaDensity *= BlockMaterials.WEIGHT;
		return world;
	}

	public static double pushForce(double base, int strength, double speed) {
		double fast = Math.max(1.0, speed / SPRINT_SPEED);
		return base * (1.0 + 0.5 * strength) * fast * fast;
	}

	public static void track(RealisticBlockEntity e) {
		RealisticPhysics p = LEVELS.computeIfAbsent((ServerLevel) e.level(), RealisticPhysics::new);
		if (p.owners.put(e.body, e) == null) {
			p.world.bodies.add(e.body);
		}
	}

	public static void tick(ServerLevel level) {
		RealisticPhysics p = LEVELS.get(level);
		if (p != null) {
			p.step();
		}
	}

	public static void reportFlow(RealisticBlockEntity e, double vx, double vy, double vz, float surfaceY) {
		e.body.flow.set(vx, vy, vz);
		e.body.flowAge = 0.0;
		if (!Float.isNaN(surfaceY)) {
			e.body.surfaceY = surfaceY;
			e.body.surfaceAge = 0.0;
		}
	}

	public static void clear() {
		LEVELS.clear();
	}

	public static void forget(ServerLevel level) {
		LEVELS.remove(level);
	}

	public static void push(RealisticBlockEntity e, double px, double py, double pz, double dx, double dy, double dz, double target, double force, double kick) {
		if (!(e.level() instanceof ServerLevel server) || e.body.mass <= 0.0) {
			return;
		}
		if (e.level().getEntity(e.owner()) instanceof ServerPlayer owner) {
			ServerPlayNetworking.send(owner, new BodyPushPayload(e.getId(), (float) px, (float) py, (float) pz, (float) dx, (float) dy, (float) dz, (float) target,
				(float) force, (float) kick));
			return;
		}
		RealisticPhysics p = LEVELS.get(server);
		if (p != null && p.owners.containsKey(e.body)) {
			p.world.pushes.add(new PhysicsWorld.Push(e.body, px, py, pz, dx, dy, dz, target, force, kick));
		}
	}

	static void explosion(RealisticBlockEntity e, Vec3 knockback) {
		RigidBody b = e.body;
		double len = knockback.length();
		if (b.mass <= 0.0 || len < 1.0E-9) {
			return;
		}
		double impulse = 20.0 * Math.min(1.0, 1500.0 / b.mass) * b.mass * len;
		var random = e.level().getRandom();
		double px = b.pos.x + (random.nextDouble() - 0.5) * 0.8;
		double py = b.pos.y + (random.nextDouble() - 0.5) * 0.8;
		double pz = b.pos.z + (random.nextDouble() - 0.5) * 0.8;
		push(e, px, py, pz, knockback.x / len, knockback.y / len, knockback.z / len, Double.POSITIVE_INFINITY, 0.0, impulse);
	}

	private void step() {
		this.world.gravity = BlockMaterials.gravity;
		this.world.gravityOf = BlockMaterials.hasGravityOverrides() ? BlockMaterials::gravityOf : null;
		for (RealisticBlockEntity body : List.copyOf(this.owners.values())) {
			body.pullFromGrid();
		}
		this.owners.entrySet().removeIf(entry -> {
			if (entry.getValue().isRemoved() || entry.getKey().cells.isEmpty()) {
				this.world.bodies.remove(entry.getKey());
				return true;
			}
			return false;
		});
		if (this.owners.isEmpty()) {
			this.jellyTick();
			return;
		}
		for (Map.Entry<RigidBody, RealisticBlockEntity> entry : this.owners.entrySet()) {
			entry.getKey().kinematic = entry.getValue().isClientAuthoritative();
		}
		this.view.clear();
		this.mobs();
		for (Map.Entry<RigidBody, RealisticBlockEntity> entry : this.owners.entrySet()) {
			if (!entry.getKey().kinematic) {
				entry.getValue().addLoads(this.world, null);
			}
		}
		double dt = 0.05 / SUBSTEPS;
		for (int s = 0; s < SUBSTEPS; s++) {
			this.world.step(this.view, dt, new PhysicsWorld.Events() {
				@Override
				public void burnedOut(RigidBody body, RigidBody.Cell cell) {
					RealisticBlockEntity e = RealisticPhysics.this.owners.get(body);
					if (e != null && RealisticPhysics.this.burnedOut.add(cell)) {
						RealisticPhysics.this.burnedOwner.put(cell, e);
					}
				}

				@Override
				public void impact(RigidBody body, int cellX, int cellY, int cellZ, double speed, double momentum, Vector3d point, Vector3d normal) {
					RealisticBlockEntity e = RealisticPhysics.this.owners.get(body);
					if (e != null) {
						RealisticPhysics.this.hits.add(new Hit(e, cellX, cellY, cellZ, speed, momentum, new Vector3d(point), new Vector3d(normal)));
					}
				}
			});
		}
		this.world.pushes.clear();
		this.world.turns.clear();
		for (Map.Entry<RigidBody, RealisticBlockEntity> entry : this.owners.entrySet()) {
			RealisticBlockEntity e = entry.getValue();
			for (RigidBody.Cell c : entry.getKey().cells) {
				if (c.burning) {
					e.burningTicks = 10;
					break;
				}
			}
			if (!entry.getKey().kinematic) {
				e.afterPhysics();
			}
		}
		if (!this.burnedOut.isEmpty()) {
			for (RigidBody.Cell cell : new ArrayList<>(this.burnedOut)) {
				RealisticBlockEntity e = this.burnedOwner.get(cell);
				Vector3d c = e.body.toWorld(cell.x + 0.5, cell.y + 0.5, cell.z + 0.5, new Vector3d());
				this.level.sendParticles(ParticleTypes.LARGE_SMOKE, c.x, c.y + 0.3, c.z, 8, 0.3, 0.3, 0.3, 0.02);
				this.level.sendParticles(ParticleTypes.FLAME, c.x, c.y, c.z, 6, 0.3, 0.3, 0.3, 0.01);
				this.level.playSound(null, c.x, c.y, c.z, SoundEvents.GENERIC_BURN, SoundSource.BLOCKS, 0.6F, 0.8F + this.level.getRandom().nextFloat() * 0.3F);
				e.removeCell(cell.x, cell.y, cell.z);
			}
			this.burnedOut.clear();
			this.burnedOwner.clear();
		}
		if (!this.hits.isEmpty()) {
			for (Hit hit : this.hits) {
				hit.entity().applyImpact(hit.x(), hit.y(), hit.z(), hit.speed(), hit.momentum(), hit.point(), hit.normal());
				this.splash(hit.point().x, hit.point().y, hit.point().z, hit.speed());
				if (this.view.boxes(hit.x(), hit.y(), hit.z()).length == 0) {
					this.splash(hit.x() + 0.5, hit.y() + 0.5, hit.z() + 0.5, hit.speed());
				}
				this.burst(hit);
			}
			this.hits.clear();
			for (RealisticBlockEntity entity : List.copyOf(this.owners.values())) {
				entity.flushImpactShape();
			}
		}
		this.fluidTick();
		this.jellyTick();
	}


	/**
	 * Splash droplets run once per game tick rather than per physics substep: they are short-lived
	 * droplets, and the solver is tuned for a full {@code 0.05} step.
	 */
	private void fluidTick() {
		if (this.world.bodies.isEmpty()) {
			this.fluid.clear();
			return;
		}
		double minX = Double.POSITIVE_INFINITY;
		double minY = Double.POSITIVE_INFINITY;
		double minZ = Double.POSITIVE_INFINITY;
		double maxX = Double.NEGATIVE_INFINITY;
		double maxY = Double.NEGATIVE_INFINITY;
		double maxZ = Double.NEGATIVE_INFINITY;
		for (RigidBody body : this.world.bodies) {
			minX = Math.min(minX, body.minX);
			minY = Math.min(minY, body.minY);
			minZ = Math.min(minZ, body.minZ);
			maxX = Math.max(maxX, body.maxX);
			maxY = Math.max(maxY, body.maxY);
			maxZ = Math.max(maxZ, body.maxZ);
		}
		for (ServerPlayer player : this.level.players()) {
			Vec3 at = player.position();
			minX = Math.min(minX, at.x - DRIP_RADIUS);
			minY = Math.min(minY, at.y - DRIP_RADIUS);
			minZ = Math.min(minZ, at.z - DRIP_RADIUS);
			maxX = Math.max(maxX, at.x + DRIP_RADIUS);
			maxY = Math.max(maxY, at.y + DRIP_RADIUS);
			maxZ = Math.max(maxZ, at.z + DRIP_RADIUS);
		}
		this.fluid.setBounds(minX - 1.0, minY - 1.0, minZ - 1.0, maxX + 1.0, maxY + 1.0, maxZ + 1.0);
		this.drips();
		this.fluid.step(this.field, this.bodies, 0.05, this.world.gravity);
	}


	/**
	 * A hard hit on squishy material bursts into a soft blob: the block keeps falling as a rigid
	 * body, and the blob of nodes squashes against terrain and the bodies around it. Clients burst
	 * the same blob from the box, so nobody needs per-node sync.
	 */
	private void burst(Hit hit) {
		if (hit.speed() < JELLY_SPEED || this.blobs.size() >= JELLY_MAX) {
			return;
		}
		RealisticBlockEntity entity = hit.entity();
		if (entity.grid() != null) {
			return;
		}
		RigidBody body = entity.body;
		RigidBody.Cell cell = body.cellAt(hit.x(), hit.y(), hit.z());
		if (cell == null || !(cell.payload instanceof BlockState state) || !BlockMaterials.soft(state)) {
			return;
		}
		int now = (int) this.level.getGameTime();
		Integer last = this.blobAt.get(body);
		if (last != null && now - last < JELLY_COOLDOWN) {
			return;
		}
		double spacing = SoftBodyConfig.SPACING;
		int axesX = Math.max(1, (int) Math.ceil((body.maxX - body.minX) / spacing));
		int axesY = Math.max(1, (int) Math.ceil((body.maxY - body.minY) / spacing));
		int axesZ = Math.max(1, (int) Math.ceil((body.maxZ - body.minZ) / spacing));
		int expected = Math.min(SoftBodyConfig.MAX_NODES, axesX * axesY * axesZ);
		SoftBody blob = SoftBody.fromBoxes(List.of(new double[]{body.minX, body.minY, body.minZ, body.maxX, body.maxY, body.maxZ}), spacing,
			body.mass / expected);
		blob.setVelocity(body.vel.x, body.vel.y, body.vel.z);
		this.world.softBodies.add(blob);
		byte kind = BlockMaterials.jellyKind(state);
		this.blobs.add(new Blob(blob, now, kind));
		SoftBlobPayload payload = new SoftBlobPayload(body.minX, body.minY, body.minZ, body.maxX, body.maxY, body.maxZ, (float) body.vel.x, (float) body.vel.y,
			(float) body.vel.z, kind);
		for (ServerPlayer player : this.level.players()) {
			if (player.distanceToSqr(hit.point().x, hit.point().y, hit.point().z) < FLUID_REACH * FLUID_REACH && ServerPlayNetworking.canSend(player, SoftBlobPayload.TYPE)) {
				ServerPlayNetworking.send(player, payload);
			}
		}
	}

	/** Blobs drip away after a few seconds, and a body that is gone stops being able to burst. */
	private void jellyTick() {
		if (this.blobs.isEmpty()) {
			return;
		}
		int now = (int) this.level.getGameTime();
		this.blobs.removeIf(blob -> {
			if (now - blob.born() <= JELLY_LIFE) {
				return false;
			}
			this.world.softBodies.remove(blob.body());
			return true;
		});
		if (this.blobs.isEmpty()) {
			this.blobAt.clear();
		} else {
			this.blobAt.entrySet().removeIf(entry -> !this.owners.containsKey(entry.getKey()));
		}
	}


	/**
	 * Throw droplets where something hit fluid, and tell the clients so they throw the same splash.
	 * Nothing happens in still air, and a splash in lava is lava.
	 */
	private void splash(double x, double y, double z, double speed) {
		if (speed < FluidConfig.SPLASH_SPEED) {
			return;
		}
		int kind = this.kindAt(x, y, z);
		if (kind < 0) {
			return;
		}
		int wanted = (int) Math.min(FluidConfig.SPLASH_MAX, Math.ceil(speed * FluidConfig.SPLASH_PER_SPEED));
		if (this.fluid.spawnSplash(this.field, x, y, z, wanted, speed, kind) == 0) {
			return;
		}
		for (ServerPlayer player : this.level.players()) {
			if (player.distanceToSqr(x, y, z) < FLUID_REACH * FLUID_REACH && ServerPlayNetworking.canSend(player, FluidSplashPayload.TYPE)) {
				ServerPlayNetworking.send(player, new FluidSplashPayload(x, y, z, (float) speed, (byte) kind));
			}
		}
	}


	/** {@link FluidParticles#WATER}, {@link FluidParticles#LAVA}, or -1 when the point holds no fluid. */
	private int kindAt(double x, double y, double z) {
		int m = this.view.medium((int) Math.floor(x), (int) Math.floor(y), (int) Math.floor(z));
		double cell = Math.floor(y);
		int water = m & PhysicsView.WATER_MASK;
		int lava = (m >> PhysicsView.LAVA_SHIFT) & PhysicsView.WATER_MASK;
		if (lava > 0 && y < cell + lava / 8.0) {
			return FluidParticles.LAVA;
		}
		if (water > 0 && y < cell + water / 8.0) {
			return FluidParticles.WATER;
		}
		return -1;
	}


	/**
	 * Water that is flowing over an edge drips droplets off the lip. Only a small box around each
	 * player is scanned, and only a few droplets are made per tick, so this stays cheap.
	 */
	private void drips() {
		int budget = DRIP_PER_TICK;
		for (ServerPlayer player : this.level.players()) {
			if (budget <= 0) {
				return;
			}
			Vec3 at = player.position();
			int cx = Mth.floor(at.x);
			int cy = Mth.floor(at.y);
			int cz = Mth.floor(at.z);
			for (int y = cy - 3; y <= cy + 3 && budget > 0; y++) {
				for (int x = cx - DRIP_RADIUS; x <= cx + DRIP_RADIUS && budget > 0; x++) {
					for (int z = cz - DRIP_RADIUS; z <= cz + DRIP_RADIUS && budget > 0; z++) {
						int m = this.view.medium(x, y, z);
						int eighths = m & PhysicsView.WATER_MASK;
						if (eighths == 0 || this.view.boxes(x, y, z).length != 0) {
							continue;
						}
						if ((this.view.medium(x, y + 1, z) & PhysicsView.WATER_MASK) != 0) {
							continue;
						}
						double[] flow = this.flowOf(x, y, z);
						if (flow == null) {
							continue;
						}
						double surface = y + eighths / 8.0;
						if (!this.fluid.spawn(x + 0.5 + flow[0] * 0.5, surface - 0.1, z + 0.5 + flow[2] * 0.5, flow[0], flow[1] - 0.4, flow[2])) {
							return;
						}
						budget--;
					}
				}
			}
		}
	}


	/** Flow of the block, or null when it is still. Scratch is reused so the solver copy stays cheap. */
	private double @Nullable [] flowOf(int x, int y, int z) {
		this.flowScratch[0] = 0.0;
		this.flowScratch[1] = 0.0;
		this.flowScratch[2] = 0.0;
		return this.view.flow(x, y, z, this.flowScratch) ? this.flowScratch : null;
	}


	private void mobs() {
		for (Map.Entry<RigidBody, RealisticBlockEntity> entry : this.owners.entrySet()) {
			RigidBody body = entry.getKey();
			AABB area = new AABB(body.minX, body.minY, body.minZ, body.maxX, body.maxY, body.maxZ).inflate(0.6);
			for (Mob mob : this.level.getEntitiesOfClass(Mob.class, area)) {
				if (mob.zza <= 0.0F) {
					continue;
				}
				AABB box = mob.getBoundingBox();
				double yaw = Math.toRadians(mob.getYRot());
				double dx = -Math.sin(yaw);
				double dz = Math.cos(yaw);
				double reach = (box.maxX - box.minX) * 0.5 + 0.1;
				double cx = (box.minX + box.maxX) * 0.5 + dx * reach;
				double cz = (box.minZ + box.maxZ) * 0.5 + dz * reach;
				for (double h : new double[]{0.25, 0.9, 1.5}) {
					double py = box.minY + Math.min(h, box.maxY - box.minY - 0.05);
					if (body.containsWorld(cx, py, cz)) {
						push(entry.getValue(), cx, py, cz, dx, 0.0, dz, Math.max(mob.getSpeed() * 20.0, 1.0), MOB_FORCE, 0.0);
						break;
					}
				}
			}
		}
	}


	/** The voxel world as the particle solver sees it: what is solid, where water moves, and what fluid absorbs droplets. */
	private final class FluidField implements FluidParticles.Field {
		@Override
		public double[][] boxes(int x, int y, int z) {
			return RealisticPhysics.this.view.boxes(x, y, z);
		}

		@Override
		public boolean fluidAt(double x, double y, double z) {
			return RealisticPhysics.this.kindAt(x, y, z) >= 0;
		}

		@Override
		public boolean flow(double x, double y, double z, double[] out) {
			return RealisticPhysics.this.view.flow((int) Math.floor(x), (int) Math.floor(y), (int) Math.floor(z), out);
		}
	}


	/** Keeps droplets out of tracked bodies and gives them back the momentum they lost. */
	private final class FluidBodies implements FluidParticles.BodyTouch {
		@Override
		public void touch(int index, double px, double py, double pz, double[] out) {
			RigidBody best = null;
			double pen = 0.0;
			double nx = 0.0;
			double ny = 0.0;
			double nz = 0.0;
			for (RigidBody body : RealisticPhysics.this.world.bodies) {
				if (body.cells.isEmpty() || px <= body.minX || px >= body.maxX || py <= body.minY || py >= body.maxY
					|| pz <= body.minZ || pz >= body.maxZ) {
					continue;
				}
				double dx = px - body.minX;
				double ex = body.maxX - px;
				double dy = py - body.minY;
				double ey = body.maxY - py;
				double dz = pz - body.minZ;
				double ez = body.maxZ - pz;
				double move = Math.min(Math.min(dx, ex), Math.min(Math.min(dy, ey), Math.min(dz, ez)));
				double mx = 0.0;
				double my = 0.0;
				double mz = 0.0;
				if (move == dx) {
					mx = -1.0;
				} else if (move == ex) {
					mx = 1.0;
				} else if (move == dy) {
					my = -1.0;
				} else if (move == ey) {
					my = 1.0;
				} else if (move == dz) {
					mz = -1.0;
				} else {
					mz = 1.0;
				}
				if (best == null || move < pen) {
					best = body;
					pen = move;
					nx = mx;
					ny = my;
					nz = mz;
				}
			}
			if (best == null) {
				return;
			}
			out[0] = nx * (pen + FLUID_SKIN);
			out[1] = ny * (pen + FLUID_SKIN);
			out[2] = nz * (pen + FLUID_SKIN);
			if (best.kinematic) {
				return;
			}
			double relative = (RealisticPhysics.this.fluid.vx(index) - best.vel.x) * nx + (RealisticPhysics.this.fluid.vy(index) - best.vel.y) * ny
				+ (RealisticPhysics.this.fluid.vz(index) - best.vel.z) * nz;
			if (relative > 0.0) {
				double impulse = FluidConfig.PARTICLE_MASS * relative;
				best.applyImpulse(px, py, pz, nx * impulse, ny * impulse, nz * impulse);
			}
		}
	}


	public static final class LevelView implements PhysicsView {
		private final Level level;
		private final Long2ObjectOpenHashMap<Object[]> shapes = new Long2ObjectOpenHashMap<>();
		private final java.util.Map<Block, Double> bounceRest = new java.util.HashMap<>();
		private static final int SHAPE_CAP = 16_384;
		private final Long2IntOpenHashMap media = new Long2IntOpenHashMap();
		private final it.unimi.dsi.fastutil.longs.Long2DoubleOpenHashMap grips = new it.unimi.dsi.fastutil.longs.Long2DoubleOpenHashMap();
		private final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
		private static final double[][] NONE = new double[0][];
		private static final double[] NO_FLOW = new double[0];
		private final Long2ObjectOpenHashMap<double[]> flows = new Long2ObjectOpenHashMap<>();

		public LevelView(Level level) {
			this.level = level;
			this.media.defaultReturnValue(-1);
		}

		public void clear() {
			this.media.clear();
			this.flows.clear();
			this.grips.clear();
		}

		/** Collision shapes survive across ticks; a changed block carries a different state and misses the cache. */
		public void clearShapes() {
			this.shapes.clear();
			this.bounceRest.clear();
		}

		private static boolean positionDependent(BlockState state) {
			Block b = state.getBlock();
			if (b instanceof FenceBlock || b instanceof WallBlock) {
				return true;
			}
			String name = b.getClass().getSimpleName();
			return name.endsWith("PaneBlock") || name.endsWith("WallBannerBlock") || name.endsWith("SkullBlock");
		}

		@Override
		public double bounce(int x, int y, int z) {
			this.pos.set(x, y, z);
			if (!this.level.hasChunkAt(this.pos)) {
				return 0.0;
			}
			Block block = this.level.getBlockState(this.pos).getBlock();
			Double cached = this.bounceRest.get(block);
			if (cached != null) {
				return cached;
			}
			double restitution = block.getBounceRestitution();
			this.bounceRest.put(block, restitution);
			return restitution;
		}

		@Override
		public double[][] boxesFor(me.skaffy.physics.RigidBody body, int x, int y, int z) {
			this.pos.set(x, y, z);
			if (this.level.hasChunkAt(this.pos)) {
				BlockState state = this.level.getBlockState(this.pos);
				int gel = me.skaffy.block.WobblyBlocks.gelKind(state);
				if (gel >= 0) {
					double volume = (body.maxX - body.minX) * (body.maxY - body.minY) * (body.maxZ - body.minZ);
					VoxelShape shape = me.skaffy.block.WobblyBlocks.sunk(this.level, this.pos.immutable(), state,
						me.skaffy.block.WobblyBlocks.topDent(volume, gel == 1), gel == 1);
					if (shape != null) {
						List<AABB> list = shape.toAabbs();
						double[][] out = new double[list.size()][];
						for (int i = 0; i < list.size(); i++) {
							AABB b = list.get(i);
							out[i] = new double[]{x + b.minX, y + b.minY, z + b.minZ, x + b.maxX, y + b.maxY, z + b.maxZ};
						}
						return out;
					}
				}
			}
			return this.boxes(x, y, z);
		}

		@Override
		public double[][] boxes(int x, int y, int z) {
			long key = BlockPos.asLong(x, y, z);
			this.pos.set(x, y, z);
			BlockState state = this.level.hasChunkAt(this.pos) ? this.level.getBlockState(this.pos) : null;
			Object[] cached = this.shapes.get(key);
			if (cached != null && cached[0] == state && !positionDependent(state)) {
				return (double[][]) cached[1];
			}
			double[][] out;
			if (state == null) {
				out = new double[][]{{x, y, z, x + 1, y + 1, z + 1}};
			} else {
				VoxelShape shape = state.getCollisionShape(this.level, this.pos);
				if (shape.isEmpty()) {
					out = NONE;
				} else {
					List<AABB> list = shape.toAabbs();
					out = new double[list.size()][];
					for (int i = 0; i < list.size(); i++) {
						AABB b = list.get(i);
						out[i] = new double[]{x + b.minX, y + b.minY, z + b.minZ, x + b.maxX, y + b.maxY, z + b.maxZ};
					}
				}
			}
			if (!positionDependent(state)) {
				if (this.shapes.size() >= SHAPE_CAP) {
					this.shapes.clear();
				}
				this.shapes.put(key, new Object[]{state, out});
			}
			return out;
		}

		@Override
		public int medium(int x, int y, int z) {
			long key = BlockPos.asLong(x, y, z);
			int cached = this.media.get(key);
			if (cached >= 0) {
				return cached;
			}
			this.pos.set(x, y, z);
			int m = 0;
			if (this.level.hasChunkAt(this.pos)) {
				BlockState state = this.level.getBlockState(this.pos);
				FluidState fluid = state.getFluidState();
				if (!fluid.isEmpty()) {
					boolean full = this.level.getFluidState(this.pos.above()).getType().isSame(fluid.getType());
					int eighths = full ? 8 : Mth.clamp(fluid.getAmount(), 1, 8);
					if (fluid.is(FluidTags.WATER)) {
						m |= eighths;
					} else if (fluid.is(FluidTags.LAVA)) {
						m |= eighths << PhysicsView.LAVA_SHIFT;
						m |= PhysicsView.FIRE;
					}
				}
				if (state.is(BlockTags.FIRE)) {
					m |= PhysicsView.FIRE;
				}
			}
			this.media.put(key, m);
			return m;
		}

		@Override
		public boolean flow(int x, int y, int z, double[] out) {
			long key = BlockPos.asLong(x, y, z);
			double[] cached = this.flows.get(key);
			if (cached == null) {
				cached = NO_FLOW;
				this.pos.set(x, y, z);
				if (this.level.hasChunkAt(this.pos)) {
					FluidState fluid = this.level.getFluidState(this.pos);
					if (!fluid.isEmpty()) {
						Vec3 f = fluid.getFlow(this.level, this.pos);
						if (f.lengthSqr() >= 1e-6) {
							cached = new double[]{f.x * 1.5, f.y * 1.5, f.z * 1.5};
						}
					}
				}
				this.flows.put(key, cached);
			}
			if (cached == NO_FLOW) {
				return false;
			}
			System.arraycopy(cached, 0, out, 0, 3);
			return true;
		}

		@Override
		public double friction(int x, int y, int z) {
			long key = BlockPos.asLong(x, y, z);
			if (this.grips.containsKey(key)) {
				return this.grips.get(key);
			}
			this.pos.set(x, y, z);
			double g = BlockMaterials.grip(this.level.getBlockState(this.pos).getBlock().getFriction());
			this.grips.put(key, g);
			return g;
		}
	}
}
