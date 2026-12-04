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
			bodies.gather(blob.body());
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
	 * A node is measured against the body grown by its own radius, and an exit that lands inside another
	 * overlapping body is rejected so a blob squeezed between two hulls does not stay buried.
	 */
	private static final class SoftBodies implements SoftBody.NodeTouch {
		/** Exit directions in the order the face depths are measured: west, east, down, up, north, south. */
		private static final int[][] EXIT_FACE = {{0, -1}, {0, 1}, {1, -1}, {1, 1}, {2, -1}, {2, 1}};

		private @Nullable PhysicsWorld world;
		private final List<RigidBody> candidates = new ArrayList<>();
		private final double[] faces = new double[6];

		/** Only bodies overlapping the blob's bounds are kept, so a node touches a handful, not every body. */
		void gather(SoftBody blob) {
			this.candidates.clear();
			PhysicsWorld world = this.world;
			if (world == null) {
				return;
			}
			double loX = blob.minX() - 1.0;
			double loY = blob.minY() - 1.0;
			double loZ = blob.minZ() - 1.0;
			double hiX = blob.maxX() + 1.0;
			double hiY = blob.maxY() + 1.0;
			double hiZ = blob.maxZ() + 1.0;
			for (RigidBody body : world.bodies) {
				if (!body.kinematic && body.maxX > loX && body.minX < hiX && body.maxY > loY && body.minY < hiY
					&& body.maxZ > loZ && body.minZ < hiZ) {
					this.candidates.add(body);
				}
			}
		}

		@Override
		public void touch(int index, double px, double py, double pz, double radius, double[] out) {
			if (this.candidates.isEmpty()) {
				return;
			}
			int axis = -1;
			double depth = 0.0;
			double sign = 0.0;
			for (RigidBody body : this.candidates) {
				// The body is grown by the node's radius: only the node centre being inside was checked
				// before, so the squishy surface around a centre resting just outside still poked into it.
				this.faces[0] = px - (body.minX - radius);
				this.faces[1] = (body.maxX + radius) - px;
				this.faces[2] = py - (body.minY - radius);
				this.faces[3] = (body.maxY + radius) - py;
				this.faces[4] = pz - (body.minZ - radius);
				this.faces[5] = (body.maxZ + radius) - pz;
				for (int f = 0; f < 6; f++) {
					double d = this.faces[f];
					if (d <= 0.0 || axis >= 0 && d >= depth - 1.0e-4) {
						continue;
					}
					int a = EXIT_FACE[f][0];
					int s = EXIT_FACE[f][1];
					// Escaping one body must not park the node inside another that overlaps it.
					if (this.overlapsAny(px + a * s * (d + CONTACT_SKIN), py + a * s * (d + CONTACT_SKIN),
						pz + a * s * (d + CONTACT_SKIN), radius)) {
						continue;
					}
					axis = a;
					depth = d;
					sign = s;
				}
			}
			if (axis < 0) {
				// Every way out lands in another body, so take the shallowest one and let the next step settle.
				for (RigidBody body : this.candidates) {
					double dx = Math.min(px - (body.minX - radius), (body.maxX + radius) - px);
					double dy = Math.min(py - (body.minY - radius), (body.maxY + radius) - py);
					double dz = Math.min(pz - (body.minZ - radius), (body.maxZ + radius) - pz);
					double d = Math.min(dx, Math.min(dy, dz));
					if (d <= 0.0 || axis >= 0 && d >= depth) {
						continue;
					}
					axis = dx == d ? 0 : dy == d ? 1 : 2;
					depth = d;
					sign = axis == 0 ? (dx <= (body.maxX + radius) - px ? -1.0 : 1.0)
						: axis == 1 ? (dy <= (body.maxY + radius) - py ? -1.0 : 1.0)
						: dz <= (body.maxZ + radius) - pz ? -1.0 : 1.0;
				}
			}
			if (axis >= 0) {
				out[axis] = sign * (depth + CONTACT_SKIN);
			}
		}

		private boolean overlapsAny(double x, double y, double z, double radius) {
			for (RigidBody body : this.candidates) {
				if (x > body.minX - radius && x < body.maxX + radius && y > body.minY - radius && y < body.maxY + radius
					&& z > body.minZ - radius && z < body.maxZ + radius) {
					return true;
				}
			}
			return false;
		}
	}
}
