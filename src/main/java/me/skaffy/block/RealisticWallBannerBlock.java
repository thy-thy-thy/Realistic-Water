package me.skaffy.block;

import net.minecraft.world.item.DyeColor;
import net.minecraft.world.level.block.WallBannerBlock;

/** Wall-mounted "Realistic Banner" counterpart of {@link RealisticBannerBlock}. */
public class RealisticWallBannerBlock extends WallBannerBlock implements RealisticBanner {
	public RealisticWallBannerBlock(DyeColor color, Properties properties) {
		super(color, properties);
	}
}
