package me.skaffy.block;

import net.minecraft.world.item.DyeColor;
import net.minecraft.world.level.block.BannerBlock;

/**
 * Standing "Realistic Banner". Behaves exactly like a vanilla banner (same block entity, patterns
 * and item model) but its flag is rendered as simulated cloth.
 */
public class RealisticBannerBlock extends BannerBlock implements RealisticBanner {
	public RealisticBannerBlock(DyeColor color, Properties properties) {
		super(color, properties);
	}
}
