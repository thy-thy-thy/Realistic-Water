package me.skaffy.net;

import me.skaffy.RealisticWater;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Where the server threw a fluid splash. Both sides run the same particle solver, so the client only
 * needs the spot, the speed and which fluid it was; the particle count follows from the speed.
 */
public record FluidSplashPayload(double x, double y, double z, float speed, byte kind) implements CustomPacketPayload {
	public static final Type<FluidSplashPayload> TYPE = new Type<>(RealisticWater.id("fluid_splash"));
	public static final StreamCodec<RegistryFriendlyByteBuf, FluidSplashPayload> CODEC = StreamCodec.composite(
		ByteBufCodecs.DOUBLE, FluidSplashPayload::x,
		ByteBufCodecs.DOUBLE, FluidSplashPayload::y,
		ByteBufCodecs.DOUBLE, FluidSplashPayload::z,
		ByteBufCodecs.FLOAT, FluidSplashPayload::speed,
		ByteBufCodecs.BYTE, FluidSplashPayload::kind,
		FluidSplashPayload::new);

	@Override
	public Type<FluidSplashPayload> type() {
		return TYPE;
	}
}
