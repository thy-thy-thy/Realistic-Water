package me.skaffy.client.soft;

import java.util.ArrayList;
import java.util.List;
import me.skaffy.physics.PhysicsView;
import me.skaffy.physics.PhysicsWorld;
import me.skaffy.physics.RigidBody;
import me.skaffy.physics.SoftBody;
import me.skaffy.physics.SoftBodyConfig;
import me.skaffy.realistic.BlockMaterials;
import me.skaffy.realistic.RealisticPhysics;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * The client's own squishy blobs. Both sides run {@link SoftBody}: the server simulates the blobs it
 * bursts out of soft material and tells us the box they were carved from, so the client carves the same
 * lattice from the same box and wobbles it locally.
 *
 * <p>Blobs are stepped once per game tick like {@code RealisticPhysics.jellyTick()}, not once per
 * physics substep, so the two sides stay in step with each other.
 */
public final class ClientSoft {
	/** One game tick in seconds; a blob is stepped once per tick. */
	private static final double TICK_DT = 0.05;
	/** How far around the player blobs may live, matching {@code ClientFluid}'s reach. */
	private static final int REACH = 10;
	/** How far past a body surface a node is placed so it is not caught inside again. */
	private static final double CONTACT_SKIN = 0.001;
	/** Ticks a blob lives before it drips away, matching the server's {@code JELLY_LIFE}. */
	private static final int LIFE = 160;
	/** Blobs kept at once, matching the server's {@code JELLY_MAX} so a collapsing wall stays cheap. */
	private static final int MAX_BLOBS = 12;
	/** How far below the player a blob may sink before it is dropped, so one falling into the void does not linger. */
	private static final double VOID_DROP = 32.0;
	private static final double[][] NO_BOXES = new double[0][0];

	private static final List<Blob> blobs = new ArrayList<>();
	private static final SoftField field = new SoftField();
	private static final SoftBodies bodies = new SoftBodies();

	private ClientSoft() {
	}

	/** One blob, how many ticks it has lived and which material it burst out of. */
	public record Blob(SoftBody body, int age, byte kind) {
	}

	/** The blobs the renderer walks, each with its age and material. */
	public static List<Blob> blobs() {
		return blobs;
	}

	/** Whether there are blobs left, so the renderer can skip the whole batch. */
	public static boolean isEmpty() {
		return blobs.isEmpty();
	}

	/**
	 * Carve a blob out of the box the server burst it from and give it the velocity the body had. The
	 * lattice follows from the box, so the client builds the same body the server is simulating.
	 */
	public static void spawn(double minX, double minY, double minZ, double maxX, double maxY, double maxZ, float vx, float vy, float vz, byte kind) {
		if (blobs.size() >= MAX_BLOBS) {
			return;
		}
		SoftBody body = SoftBody.fromBoxes(List.of(new double[]{minX, minY, minZ, maxX, maxY, maxZ}), SoftBodyConfig.SPACING, SoftBodyConfig.NODE_MASS);
		body.setVelocity(vx, vy, vz);
		blobs.add(new Blob(body, 0, kind));
	}

	/** Forget every blob, for leaving a world. */
	public static void clear() {
		blobs.clear();
		field.view = null;
		bodies.world = null;
	}

	/**
	 * Advance the blobs one game tick against the voxel world and the bodies that just moved.
	 * {@code view} and {@code world} are the client's physics view and world from {@code ClientBodies}.
	 */
	public static void tick(ClientLevel level, RealisticPhysics.@Nullable LevelView view, PhysicsWorld world) {
		field.view = view;
		bodies.world = world;
		LocalPlayer player = Minecraft.getInstance().player;
		if (player == null) {
			return;
		}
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
		double floor = Math.min(minY, level.getMinY() - VOID_DROP);
		double loX = minX;
		double loY = minY;
		double loZ = minZ;
		double hiX = maxX;
		double hiY = maxY;
		double hiZ = maxZ;
		blobs.removeIf(blob -> blob.age() >= LIFE || blob.body().outside(loX, loY, loZ, hiX, hiY, hiZ) || blob.body().lowestY() < floor);
		for (int i = 0; i < blobs.size(); i++) {
			Blob blob = blobs.get(i);
			blob.body().step(field, bodies, TICK_DT, BlockMaterials.gravity);
			blobs.set(i, new Blob(blob.body(), blob.age() + 1, blob.kind()));
		}
	}

	/** The voxel world as the soft-body solver sees it: solid boxes, fluid level and flow. */
	private static final class SoftField implements PhysicsView {
		private RealisticPhysics.@Nullable LevelView view;

		@Override
		public double[][] boxes(int x, int y, int z) {
			RealisticPhysics.LevelView view = this.view;
			return view == null ? NO_BOXES : view.boxes(x, y, z);
		}

		@Override
		public int medium(int x, int y, int z) {
			RealisticPhysics.LevelView view = this.view;
			return view == null ? 0 : view.medium(x, y, z);
		}
	}

	/**
	 * Pushes nodes out of a body through its shallowest face. These bodies belong to this side and are
	 * moved by the body solver, so the blob's momentum is not handed back; only the position is corrected.
	 */
	private static final class SoftBodies implements SoftBody.NodeTouch {
		private @Nullable PhysicsWorld world;

		@Override
		public void touch(int index, double px, double py, double pz, double radius, double[] out) {
			PhysicsWorld world = this.world;
			if (world == null) {
				return;
			}
			int axis = -1;
			double depth = Double.MAX_VALUE;
			double sign = 0.0;
			for (RigidBody body : world.bodies) {
				if (body.kinematic || px < body.minX || px > body.maxX || py < body.minY || py > body.maxY || pz < body.minZ || pz > body.maxZ) {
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
				out[axis] = sign * (depth + radius + CONTACT_SKIN);
			}
		}
	}
}
