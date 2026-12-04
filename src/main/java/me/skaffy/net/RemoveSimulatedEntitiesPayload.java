package me.skaffy.net;

import me.skaffy.RealisticWater;
import me.skaffy.realistic.RealisticBlockEntity;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Clears simulated physics bodies and realistic boats around the player without going through
 * `/kill @e[...]`: vanilla replies "No entity was found" when the selector matches nothing, and
 * `/water remove all` used to print that twice. Bodies are dropped straight from the level here,
 * so an empty area stays quiet. Boats subclass RealisticBlockEntity, so one scan covers both.
 */
public record RemoveSimulatedEntitiesPayload(int radiusChunks) implements CustomPacketPayload {
	public static final Type<RemoveSimulatedEntitiesPayload> TYPE = new Type<>(RealisticWater.id("remove_simulated_entities"));
	public static final StreamCodec<RegistryFriendlyByteBuf, RemoveSimulatedEntitiesPayload> CODEC = StreamCodec.of(
		(buf, p) -> buf.writeVarInt(p.radiusChunks),
		buf -> new RemoveSimulatedEntitiesPayload(buf.readVarInt()));

	@Override
	public Type<RemoveSimulatedEntitiesPayload> type() {
		return TYPE;
	}

	public int apply(ServerPlayer player) {
		ServerLevel level = player.level();
		int radius = Math.clamp(this.radiusChunks, 1, 64);
		double reach = radius * 16.0;
		Vec3 at = player.position();
		AABB area = new AABB(at.x - reach, at.y - reach, at.z - reach, at.x + reach, at.y + reach, at.z + reach);
		int removed = 0;
		for (RealisticBlockEntity body : level.getEntities(EntityTypeTest.<net.minecraft.world.entity.Entity, RealisticBlockEntity>forClass(
			RealisticBlockEntity.class), area, e -> true)) {
			if (body.isRemoved() || body.distanceToSqr(at) > reach * reach) {
				continue;
			}
			body.discard();
			removed++;
		}
		return removed;
	}
}
