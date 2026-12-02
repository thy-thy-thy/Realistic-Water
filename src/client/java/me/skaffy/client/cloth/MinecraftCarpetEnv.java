package me.skaffy.client.cloth;

import java.util.List;
import me.skaffy.client.water.WaterSettings;
import me.skaffy.client.water.WaterWorld;
import me.skaffy.ocean.OceanWaves;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * Wires {@link CarpetClothSim} to a real client world: block collision shapes for smart pinning,
 * nearby entities for footsteps, fluid height/flow for water, realistic-ocean waves from
 * {@link WaterWorld}/{@link OceanWaves} and the same weather-driven wind the other cloth systems use.
 */
public final class MinecraftCarpetEnv implements CarpetClothSim.Env {
	private static final double POINT_EPS = 2.0e-4;
	private static final int SUPPORT_SEARCH = 3;

	private final ClientLevel level;
	private final BlockPos base;
	private final BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();

	// Per-tick caches. The simulation, renderer and every node sample run on the client thread, so
	// caching by game time keeps sampling cheap even with many carpets on screen.
	private long wavesTick = Long.MIN_VALUE;
	private OceanWaves.Waves cachedWaves;
	private final int[] sea = new int[1];

	public MinecraftCarpetEnv(ClientLevel level, BlockPos base) {
		this.level = level;
		this.base = base;
	}

	public ClientLevel level() {
		return this.level;
	}

	public BlockPos base() {
		return this.base;
	}

	// ---------------------------------------------------------------------------------------------
	// Block/fluid queries
	// ---------------------------------------------------------------------------------------------

	@Override
	public boolean solidAt(double x, double y, double z) {
		int bx = Mth.floor(x);
		int by = Mth.floor(y);
		int bz = Mth.floor(z);
		if (!this.level.hasChunkAt(new BlockPos(bx, by, bz))) {
			return false;
		}
		BlockState state = this.level.getBlockState(this.cursor.set(bx, by, bz));
		if (state.isAir()) {
			return false;
		}
		VoxelShape shape = state.getCollisionShape(this.level, this.cursor);
		if (shape.isEmpty()) {
			return false;
		}
		double px = x - bx;
		double py = y - by;
		double pz = z - bz;
		for (AABB box : shape.toAabbs()) {
			if (px >= box.minX - POINT_EPS && px <= box.maxX + POINT_EPS
				&& py >= box.minY - POINT_EPS && py <= box.maxY + POINT_EPS
				&& pz >= box.minZ - POINT_EPS && pz <= box.maxZ + POINT_EPS) {
				return true;
			}
		}
		return false;
	}

	@Override
	public boolean supportedBelow(double x, double y, double z) {
		int bx = Mth.floor(x);
		int bz = Mth.floor(z);
		double px = x - bx;
		double pz = z - bz;
		int top = Mth.floor(y);
		for (int dy = 0; dy >= -SUPPORT_SEARCH; dy--) {
			int by = top + dy;
			if (!this.level.hasChunkAt(new BlockPos(bx, by, bz))) {
				continue;
			}
			BlockState state = this.level.getBlockState(this.cursor.set(bx, by, bz));
			if (state.isAir()) {
				continue;
			}
			VoxelShape shape = state.getCollisionShape(this.level, this.cursor);
			if (shape.isEmpty()) {
				continue;
			}
			for (AABB box : shape.toAabbs()) {
				if (px < box.minX - POINT_EPS || px > box.maxX + POINT_EPS
					|| pz < box.minZ - POINT_EPS || pz > box.maxZ + POINT_EPS) {
					continue;
				}
				double boxTop = by + box.maxY;
				if (boxTop <= y + 0.075 && boxTop >= y - 1.5) {
					return true;
				}
			}
		}
		return false;
	}

	@Override
	public boolean waterAt(double x, double y, double z) {
		int bx = Mth.floor(x);
		int by = Mth.floor(y);
		int bz = Mth.floor(z);
		if (!this.level.hasChunkAt(new BlockPos(bx, by, bz))) {
			return false;
		}
		FluidState fluid = this.level.getFluidState(this.cursor.set(bx, by, bz));
		if (fluid.isEmpty()) {
			return false;
		}
		float height = fluid.getHeight(this.level, this.cursor);
		return y - by <= height + POINT_EPS;
	}

	@Override
	public double waterSurfaceAt(double x, double z, double y) {
		int bx = Mth.floor(x);
		int bz = Mth.floor(z);
		int top = Mth.floor(y);
		double best = Double.NaN;

		// Normal (vanilla or realistic) water blocks: scan a couple of blocks up and down for the
		// highest fluid surface covering this column.
		for (int by = top + 2; by >= top - 3; by--) {
			if (!this.level.hasChunkAt(new BlockPos(bx, by, bz))) {
				continue;
			}
			FluidState fluid = this.level.getFluidState(this.cursor.set(bx, by, bz));
			if (fluid.isEmpty()) {
				continue;
			}
			double surface = by + fluid.getHeight(this.level, this.cursor);
			if (Double.isNaN(best) || surface > best) {
				best = surface;
			}
		}
		if (!Double.isNaN(best)) {
			return best;
		}

		// Realistic ocean: the sea surface can be higher than the block fluid (wave crests), so use
		// WaterWorld's per-column sea data and add the analytic wave height from OceanWaves.
		if (WaterSettings.realisticOcean) {
			return this.realisticSeaSurface(x, z, top);
		}
		return Double.NaN;
	}

	private double realisticSeaSurface(double x, double z, int aroundY) {
		WaterWorld world = WaterWorld.get();
		if (!world.gpuReady()) {
			return Double.NaN;
		}
		int bx = Mth.floor(x);
		int bz = Mth.floor(z);
		world.seaColumns(bx, bz, 1, aroundY, this.sea);
		int word = this.sea[0];
		if (word == 0) {
			return Double.NaN;
		}
		int top = (word & 511) - 256 + aroundY;
		if (Math.abs(top - aroundY) > 24) {
			return Double.NaN;
		}
		return top + this.waves().height(x, z);
	}

	@Override
	public boolean flow(double x, double y, double z, double[] out) {
		boolean any = false;
		int bx = Mth.floor(x);
		int by = Mth.floor(y);
		int bz = Mth.floor(z);
		if (this.level.hasChunkAt(new BlockPos(bx, by, bz))) {
			FluidState fluid = this.level.getFluidState(this.cursor.set(bx, by, bz));
			if (!fluid.isEmpty()) {
				Vec3 vec = fluid.getFlow(this.level, this.cursor);
				if (vec.lengthSqr() > 1.0e-8) {
					out[0] = vec.x;
					out[1] = vec.y;
					out[2] = vec.z;
					any = true;
				}
			}
		}
		if (WaterSettings.realisticOcean) {
			double[] velocity = this.waves().velocity(x, z, -0.5);
			out[0] += velocity[0] * 0.6;
			out[1] += velocity[1] * 0.4;
			out[2] += velocity[2] * 0.6;
			any = true;
		}
		return any;
	}

	// ---------------------------------------------------------------------------------------------
	// Wind and entities
	// ---------------------------------------------------------------------------------------------

	@Override
	public void wind(long tick, double[] out) {
		long gameTime = this.level.getGameTime();
		float weather = OceanWaves.weather(this.level);
		double seconds = gameTime / 20.0;
		// Slow direction drift plus a gusty amplitude, mirroring ClothGrid's banner wind.
		double angle = 0.6 + 0.9 * Math.sin(Math.PI * 2.0 * gameTime / (24000.0 * 5.0));
		double gust = 0.65 + 0.55 * Math.sin(seconds * 3.1 + 0.7) + 0.25 * Math.cos(seconds * 7.4);
		double scale = (0.25 + 0.75 * weather) * Math.max(0.0, gust);
		out[0] = Math.cos(angle) * scale;
		out[1] = 0.08 * scale * Math.sin(seconds * 5.2);
		out[2] = Math.sin(angle) * scale;
	}

	@Override
	public void entities(double minX, double minY, double minZ, double maxX, double maxY, double maxZ,
		CarpetClothSim.EntityVisitor visitor) {
		AABB box = new AABB(minX, minY, minZ, maxX, maxY, maxZ);
		List<Entity> entities = this.level.getEntities((Entity) null, box, Entity::isAlive);
		for (Entity entity : entities) {
			AABB bounds = entity.getBoundingBox();
			visitor.visit(bounds.minX, bounds.minY, bounds.minZ, bounds.maxX, bounds.maxY, bounds.maxZ,
				weightOf(entity));
		}
	}

	private static double weightOf(Entity entity) {
		if (entity instanceof Player) {
			return 1.5;
		}
		if (entity instanceof me.skaffy.realistic.RealisticBlockEntity) {
			return 1.6;
		}
		if (entity instanceof LivingEntity) {
			return 1.0;
		}
		return 0.5;
	}

	// ---------------------------------------------------------------------------------------------
	// Wave cache
	// ---------------------------------------------------------------------------------------------

	private OceanWaves.Waves waves() {
		long tick = this.level.getGameTime();
		if (tick != this.wavesTick) {
			this.wavesTick = tick;
			this.cachedWaves = OceanWaves.at(tick, 0.0F, OceanWaves.weather(this.level));
		}
		return this.cachedWaves;
	}
}
