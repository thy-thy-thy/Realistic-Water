package me.skaffy.net;

import me.skaffy.RealisticWater;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * A squishy blob the server burst out of a soft block. Both sides run the same soft-body solver, so
 * the client only needs the box the blob was carved from, the velocity it inherits and which material
 * it is; the node lattice follows from the box, so both sides build the same body.
 */
public record SoftBlobPayload(double minX, double minY, double minZ, double maxX, double maxY, double maxZ, float vx, float vy, float vz, byte kind) implements CustomPacketPayload {
	public static final Type<SoftBlobPayload> TYPE = new Type<>(RealisticWater.id("soft_blob"));
	public static final StreamCodec<RegistryFriendlyByteBuf, SoftBlobPayload> CODEC = StreamCodec.composite(
		ByteBufCodecs.DOUBLE, SoftBlobPayload::minX,
		ByteBufCodecs.DOUBLE, SoftBlobPayload::minY,
		ByteBufCodecs.DOUBLE, SoftBlobPayload::minZ,
		ByteBufCodecs.DOUBLE, SoftBlobPayload::maxX,
		ByteBufCodecs.DOUBLE, SoftBlobPayload::maxY,
		ByteBufCodecs.DOUBLE, SoftBlobPayload::maxZ,
		ByteBufCodecs.FLOAT, SoftBlobPayload::vx,
		ByteBufCodecs.FLOAT, SoftBlobPayload::vy,
		ByteBufCodecs.FLOAT, SoftBlobPayload::vz,
		ByteBufCodecs.BYTE, SoftBlobPayload::kind,
		SoftBlobPayload::new);

	@Override
	public Type<SoftBlobPayload> type() {
		return TYPE;
	}
}
