package me.skaffy.client.cloth;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;

public final class ClothManager {
	private static final class Entry {
		final ClothGrid grid;
		long lastTick;

		Entry(ClothGrid grid, long tick) {
			this.grid = grid;
			this.lastTick = tick;
		}
	}

	private static final Long2ObjectOpenHashMap<Entry> BANNERS = new Long2ObjectOpenHashMap<>();
	private static final Map<UUID, Entry> CAPES = new HashMap<>();

	private ClothManager() {
	}

	/**
	 * The banner's 2 px pole/crossbar sits about 0.021 blocks behind the flag plane, so cloth may not swing
	 * further back than that or it visibly clips through the pole.
	 */
	private static final float BANNER_MIN_OUTWARD = -0.012F;
	/** Capes may swing a little way into the player's back before being pushed out again. */
	private static final float CAPE_MIN_OUTWARD = -0.04F;

	public static ClothGrid banner(ClientLevel level, BlockPos pos, Vec3 topLeft, Vec3 topRight, Vec3 outwardNormal) {
		long key = pos.asLong();
		long now = level.getGameTime();
		Entry entry = BANNERS.get(key);
		if (entry == null) {
			// Vanilla banner flag: 20 px wide, 40 px tall at the banner model's 2/3 scale => 0.833 x 1.667 blocks.
			// Banners collide with solid blocks: a flag hanging beside or into a wall must not clip through it.
			entry = new Entry(new ClothGrid(5, 9, 0.8333F, 1.6667F, true), now - 1L);
			BANNERS.put(key, entry);
		}
		if (entry.lastTick != now) {
			entry.lastTick = now;
			entry.grid.step(level, topLeft, topRight, outwardNormal, 1.0F, 1.0F, BANNER_MIN_OUTWARD);
		}
		return entry.grid;
	}

	public static ClothGrid cape(ClientLevel level, UUID uuid, Vec3 topLeft, Vec3 topRight, Vec3 outwardNormal) {
		long now = level.getGameTime();
		Entry entry = CAPES.get(uuid);
		if (entry == null) {
			// A cape rides on the player, so it keeps only the body plane: solid blocks below the shoulders
			// would lift the hem off the ground the wearer is standing on.
			entry = new Entry(new ClothGrid(5, 9, 0.625F, 1.0F, false), now - 1L);
			CAPES.put(uuid, entry);
		}
		if (entry.lastTick != now) {
			entry.lastTick = now;
			entry.grid.step(level, topLeft, topRight, outwardNormal, 1.15F, 1.0F, CAPE_MIN_OUTWARD);
		}
		return entry.grid;
	}

	public static void tick(Minecraft mc) {
		ClientLevel level = mc.level;
		if (level == null) {
			BANNERS.clear();
			CAPES.clear();
			return;
		}
		long now = level.getGameTime();
		BANNERS.values().removeIf(e -> now - e.lastTick > 40L);
		CAPES.values().removeIf(e -> now - e.lastTick > 40L);
	}
}
