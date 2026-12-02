package me.skaffy.client.fluid;

import java.util.IdentityHashMap;
import me.skaffy.physics.FluidConfig;
import me.skaffy.physics.FluidParticles;
import me.skaffy.physics.PhysicsView;
import me.skaffy.physics.PhysicsWorld;
import me.skaffy.physics.RigidBody;
import me.skaffy.realistic.BlockMaterials;
import me.skaffy.realistic.RealisticPhysics;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * The client's own splash droplets. Both sides run {@link FluidParticles}: the server simulates the
 * bodies it owns and tells us where it threw a splash, while the bodies the local player knocks around
 * are simulated here and splash here.
 *
 * <p>Droplets are stepped once per game tick like {@code RealisticPhysics.fluidTick()}, not once per
 * physics substep, so the two sides stay in step with each other.
 */
public final class ClientFluid {
	/** One game tick in seconds; the fluid is stepped once per tick. */
	private static final double TICK_DT = 0.05;
	/** How far around the player droplets may live, matching the server's drip range. */
	private static final int REACH = 10;
	/** How far past a body surface a droplet is placed so it is not caught inside again. */
	private static final double CONTACT_SKIN = 0.001;
	/** Ticks a body waits before throwing another splash, so sinking through water does not spray every tick. */
	private static final long SPLASH_COOLDOWN = 8L;
	private static final double[][] NO_BOXES = new double[0][0];

	private static final FluidParticles particles = new FluidParticles();
	private static final FluidField field = new FluidField();
	private static final FluidBodies bodies = new FluidBodies();
	private static final IdentityHashMap<RigidBody, Long> lastSplash = new IdentityHashMap<>();

	private ClientFluid() {
	}

	/** The solver the renderer reads positions, velocities, ages and kinds from. */
	public static FluidParticles particles() {
		return particles;
	}

	/** Whether there are droplets left, so the renderer can skip the whole batch. */
	public static boolean isEmpty() {
		return particles.isEmpty();
	}

	/**
	 * Advance the droplets one game tick against the voxel world and the bodies that just moved.
	 * {@code view} and {@code world} are the client's physics view and world from {@code ClientBodies}.
	 */
	public static void tick(ClientLevel level, RealisticPhysics.@Nullable LevelView view, PhysicsWorld world) {
		field.view = view;
		bodies.world = world;
		LocalPlayer player = Minecraft.getInstance().player;
		if (player == null) {
			return;
		}
		impacts(level, world);
		Vec3 at = player.position();
		double minX = at.x - REACH;
		double minY = at.y - REACH;
		double minZ = at.z - REACH;
		double maxX = at.x + REACH;
		double maxY = at.y + REACH;
		double maxZ = at.z + REACH;
		for (RigidBody body : world.bodies) {
			minX = Math.min(minX, body.minX);
			minY = Math.min(minY, body.minY);
			minZ = Math.min(minZ, body.minZ);
			maxX = Math.max(maxX, body.maxX);
			maxY = Math.max(maxY, body.maxY);
			maxZ = Math.max(maxZ, body.maxZ);
		}
		particles.setBounds(minX, minY, minZ, maxX, maxY, maxZ);
		particles.step(field, bodies, TICK_DT, BlockMaterials.gravity);
	}

	/**
	 * Throw a splash of {@code kind} at {@code x/y/z}. The particle count follows the impact speed, the
	 * same way the server counts it, so both sides throw the same splash from the same impact.
	 */
	public static void splash(double x, double y, double z, double speed, int kind) {
		if (speed < FluidConfig.SPLASH_SPEED) {
			return;
		}
		int wanted = (int) Math.min(FluidConfig.SPLASH_MAX, Math.ceil(speed * FluidConfig.SPLASH_PER_SPEED));
		particles.spawnSplash(field, x, y, z, wanted, speed, kind);
	}

	/** Forget every droplet, for leaving a world. */
	public static void clear() {
		particles.clear();
		lastSplash.clear();
		field.view = null;
		bodies.world = null;
	}

	/**
	 * Droplets from bodies this side drives: a fast body whose low point sits in fluid throws a splash,
	 * like {@code RealisticPhysics.splash()} does for the bodies the server owns.
	 */
	private static void impacts(ClientLevel level, PhysicsWorld world) {
		long now = level.getGameTime();
		for (RigidBody body : world.bodies) {
			if (body.kinematic) {
				continue;
			}
			double speed = Math.sqrt(body.vel.x * body.vel.x + body.vel.y * body.vel.y + body.vel.z * body.vel.z);
			if (speed < FluidConfig.SPLASH_SPEED) {
				continue;
			}
			Long before = lastSplash.get(body);
			if (before != null && now - before < SPLASH_COOLDOWN) {
				continue;
			}
			double x = (body.minX + body.maxX) * 0.5;
			double y = body.minY;
			double z = (body.minZ + body.maxZ) * 0.5;
			int kind = fluidKind(x, y, z);
			if (kind < 0) {
				continue;
			}
			lastSplash.put(body, now);
			splash(x, y, z, speed, kind);
		}
	}

	/** {@link FluidParticles#WATER} or {@link FluidParticles#LAVA} covering this point, or -1 for none. */
	private static int fluidKind(double x, double y, double z) {
		RealisticPhysics.LevelView view = field.view;
		if (view == null) {
			return -1;
		}
		int medium = view.medium(Mth.floor(x), Mth.floor(y), Mth.floor(z));
		if ((medium & PhysicsView.WATER_MASK) > 0) {
			return FluidParticles.WATER;
		}
		if (((medium >>> PhysicsView.LAVA_SHIFT) & PhysicsView.WATER_MASK) > 0) {
			return FluidParticles.LAVA;
		}
		return -1;
	}

	/** The voxel world as the particle solver sees it: solid boxes, fluid level and flow. */
	private static final class FluidField implements FluidParticles.Field {
		private RealisticPhysics.@Nullable LevelView view;

		@Override
		public double[][] boxes(int x, int y, int z) {
			RealisticPhysics.LevelView view = this.view;
			return view == null ? NO_BOXES : view.boxes(x, y, z);
		}

		@Override
		public boolean fluidAt(double x, double y, double z) {
			RealisticPhysics.LevelView view = this.view;
			if (view == null) {
				return false;
			}
			int block = Mth.floor(y);
			int medium = view.medium(Mth.floor(x), block, Mth.floor(z));
			double water = (medium & PhysicsView.WATER_MASK) / 8.0;
			if (water > 0.0 && y < block + water) {
				return true;
			}
			double lava = ((medium >>> PhysicsView.LAVA_SHIFT) & PhysicsView.WATER_MASK) / 8.0;
			return lava > 0.0 && y < block + lava;
		}

		@Override
		public boolean flow(double x, double y, double z, double[] out) {
			RealisticPhysics.LevelView view = this.view;
			return view != null && view.flow(Mth.floor(x), Mth.floor(y), Mth.floor(z), out);
		}
	}

	/**
	 * Pushes droplets out of a body through its shallowest face. These bodies belong to this side and
	 * are moved by the body solver, so the droplets' momentum is not handed back; only the position is
	 * corrected.
	 */
	private static final class FluidBodies implements FluidParticles.BodyTouch {
		private @Nullable PhysicsWorld world;

		@Override
		public void touch(int index, double px, double py, double pz, double[] out) {
			PhysicsWorld world = this.world;
			if (world == null) {
				return;
			}
			int axis = -1;
			double depth = Double.MAX_VALUE;
			double sign = 0.0;
			for (RigidBody body : world.bodies) {
				if (px < body.minX || px > body.maxX || py < body.minY || py > body.maxY || pz < body.minZ || pz > body.maxZ) {
					continue;
				}
				double dx = Math.min(px - body.minX, body.maxX - px);
				double dy = Math.min(py - body.minY, body.maxY - py);
				double dz = Math.min(pz - body.minZ, body.maxZ - pz);
				if (dx < depth) {
					depth = dx;
					axis = 0;
					sign = dx <= body.maxX - px ? -1.0 : 1.0;
				}
				if (dy < depth) {
					depth = dy;
					axis = 1;
					sign = dy <= body.maxY - py ? -1.0 : 1.0;
				}
				if (dz < depth) {
					depth = dz;
					axis = 2;
					sign = dz <= body.maxZ - pz ? -1.0 : 1.0;
				}
			}
			if (axis >= 0) {
				out[axis] = sign * (depth + CONTACT_SKIN);
			}
		}
	}
}
