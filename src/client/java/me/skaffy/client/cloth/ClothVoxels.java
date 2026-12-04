package me.skaffy.client.cloth;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * The solid block AABBs around a piece of cloth, in world coordinates, for
 * {@link ClothSolidCollision} to push vertices out of.
 *
 * <p>Rebuilt every simulation step (shapes change when blocks change), gathered once for the cloth's
 * bounding box so a 5x9 banner costs a few dozen block lookups instead of one per vertex per probe.
 * Adjacent blocks are collected together, which is what keeps fabric pressed into a wall corner or a seam
 * between two wall blocks clear of both.</p>
 */
public final class ClothVoxels implements ClothSolidCollision.Boxes {
	/** Largest number of boxes collected in a step, bounding the cost around dense or broken terrain. */
	private static final int MAX_BOXES = 128;
	/** Largest span scanned on any axis; cloth never spans more than a couple of blocks. */
	private static final int MAX_SPAN = 8;

	private double[] boxes = new double[MAX_BOXES * 6];
	private int count;
	private final BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();

	/** Collects every solid collision box inside the given world AABB. */
	public void collect(ClientLevel level, double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
		this.count = 0;

		int x0 = Mth.floor(minX);
		int y0 = Mth.floor(minY);
		int z0 = Mth.floor(minZ);
		int x1 = Math.min(Mth.floor(maxX), x0 + MAX_SPAN);
		int y1 = Math.min(Mth.floor(maxY), y0 + MAX_SPAN);
		int z1 = Math.min(Mth.floor(maxZ), z0 + MAX_SPAN);

		for (int bx = x0; bx <= x1; bx++) {
			for (int by = y0; by <= y1; by++) {
				for (int bz = z0; bz <= z1; bz++) {
					if (this.count >= MAX_BOXES) {
						return;
					}
					if (!level.hasChunkAt(this.cursor.set(bx, by, bz))) {
						continue;
					}
					BlockState state = level.getBlockState(this.cursor);
					if (state.isAir()) {
						continue;
					}
					VoxelShape shape = state.getCollisionShape(level, this.cursor);
					if (shape.isEmpty()) {
						continue;
					}
					for (AABB box : shape.toAabbs()) {
						if (this.count >= MAX_BOXES) {
							return;
						}
						int offset = this.count * 6;
						this.boxes[offset] = bx + box.minX;
						this.boxes[offset + 1] = by + box.minY;
						this.boxes[offset + 2] = bz + box.minZ;
						this.boxes[offset + 3] = bx + box.maxX;
						this.boxes[offset + 4] = by + box.maxY;
						this.boxes[offset + 5] = bz + box.maxZ;
						this.count++;
					}
				}
			}
		}
	}

	@Override
	public int count() {
		return this.count;
	}

	@Override
	public double minX(int index) {
		return this.boxes[index * 6];
	}

	@Override
	public double minY(int index) {
		return this.boxes[index * 6 + 1];
	}

	@Override
	public double minZ(int index) {
		return this.boxes[index * 6 + 2];
	}

	@Override
	public double maxX(int index) {
		return this.boxes[index * 6 + 3];
	}

	@Override
	public double maxY(int index) {
		return this.boxes[index * 6 + 4];
	}

	@Override
	public double maxZ(int index) {
		return this.boxes[index * 6 + 5];
	}
}
