package me.skaffy.client.rt;

import java.util.HashMap;
import java.util.Map;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * Builds a {@link Scene} out of the blocks around the player so the path tracer can render an
 * approximation of the live world view. Each block contributes its collision boxes (so slabs, fences,
 * stairs and partial shapes are approximated correctly) with an albedo taken from its map colour, and
 * every fluid surface becomes a transmissive water/lava quad.
 *
 * <p>This is deliberately simple (no textures, no biome tinting, no block entity tricks); it is meant
 * as a path-traced preview of the world geometry, not a replacement for the Vulkan renderer.
 */
public final class McSceneBuilder {
	private static final Map<Integer, Material> MATERIALS = new HashMap<>();

	private McSceneBuilder() {
	}

	public static Scene build(ClientLevel level, Vec3 eye, int radius, int verticalRadius) {
		Scene scene = new Scene();
		scene.setSky(0.18, 0.34, 0.62, 0.68, 0.80, 0.94, 0.22, 0.21, 0.19);
		scene.setSun(0.45, 0.72, 0.32, 1.0, 0.96, 0.88, 2600.0);

		BlockPos origin = BlockPos.containing(eye);
		BlockPos min = origin.offset(-radius, -verticalRadius, -radius);
		BlockPos max = origin.offset(radius, verticalRadius, radius);

		for (BlockPos pos : BlockPos.betweenClosed(min, max)) {
			if (!level.hasChunkAt(pos)) {
				continue;
			}
			BlockState state = level.getBlockState(pos);
			FluidState fluid = level.getFluidState(pos);
			if (!fluid.isEmpty()) {
				float height = fluid.getHeight(level, pos);
				if (height > 0.05F) {
					Material fluidMaterial = fluid.getType().is(FluidTags.LAVA)
						? Material.emissive(1.0, 0.42, 0.10, 2.5)
						: Material.water(0.06, 0.24, 0.42, 1.333);
					addFluidSurface(scene, pos, height, fluidMaterial);
				}
			}
			if (state.isAir()) {
				continue;
			}
			VoxelShape shape = state.getCollisionShape(level, pos);
			if (shape.isEmpty()) {
				continue;
			}
			Material material = materialFor(state.getBlock().defaultMapColor().col);
			for (AABB box : shape.toAabbs()) {
				scene.addBox(
					pos.getX() + box.minX, pos.getY() + box.minY, pos.getZ() + box.minZ,
					pos.getX() + box.maxX, pos.getY() + box.maxY, pos.getZ() + box.maxZ,
					material);
			}
		}
		scene.build();
		return scene;
	}

	private static void addFluidSurface(Scene scene, BlockPos pos, float height, Material material) {
		double x0 = pos.getX();
		double x1 = x0 + 1.0;
		double z0 = pos.getZ();
		double z1 = z0 + 1.0;
		double y = pos.getY() + height;
		scene.addTriangle(x0, y, z0, x1, y, z0, x1, y, z1, material);
		scene.addTriangle(x0, y, z0, x1, y, z1, x0, y, z1, material);
	}

	private static Material materialFor(int mapColor) {
		int rgb = mapColor & 0xFFFFFF;
		if (rgb == 0) {
			rgb = 0x8A8A8A;
		}
		return MATERIALS.computeIfAbsent(rgb, value -> {
			double r = ((value >> 16) & 0xFF) / 255.0;
			double g = ((value >> 8) & 0xFF) / 255.0;
			double b = (value & 0xFF) / 255.0;
			// Map colours are already quite saturated; nudge them towards a neutral albedo.
			return Material.diffuse(0.75 + r * 0.25, 0.75 + g * 0.25, 0.75 + b * 0.25);
		});
	}
}
