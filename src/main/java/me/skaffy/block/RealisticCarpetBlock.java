package me.skaffy.block;

import net.minecraft.tags.ItemTags;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.Item;

public class RealisticCarpetBlock extends LooseLayerBlock {
	public RealisticCarpetBlock(Properties properties) {
		super(properties);
	}

	/**
	 * Vanilla has no item tag for shears, so the closest useful tag is the carpet tag itself: holding any
	 * carpet item reveals the loose layer shape (just like holding the layer block's own item does).
	 */
	@Override
	protected TagKey<Item> digTool() {
		return ItemTags.WOOL_CARPETS;
	}
}
