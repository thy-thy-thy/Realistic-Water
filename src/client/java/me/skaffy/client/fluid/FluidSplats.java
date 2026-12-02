package me.skaffy.client.fluid;

import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.Map;
import me.skaffy.client.compat.FrameTarget;
import me.skaffy.client.vk.Desc;
import me.skaffy.client.vk.GraphicsProgram;
import me.skaffy.client.vk.Sampler;
import me.skaffy.client.vk.Vk;
import me.skaffy.client.vk.VkBuf;
import me.skaffy.client.vk.VkTex;
import me.skaffy.client.water.WaterWorld;
import me.skaffy.physics.FluidConfig;
import me.skaffy.physics.FluidParticles;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.client.renderer.state.level.SkyRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.jspecify.annotations.Nullable;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VkCommandBuffer;

/**
 * Draws the splash droplets as camera-facing quads, one instance per droplet. The positions are kept
 * relative to the camera's block so they stay accurate far from the origin, and every instance carries
 * its own light levels so a droplet in a dark cave is not lit like one in daylight.
 *
 * <p>Instances are uploaded every frame from {@link ClientFluid}; dead droplets are simply not written,
 * and the draw only asks for the ones that are live.
 */
public final class FluidSplats implements AutoCloseable {
	/** Droplets in one batch. {@code FluidConfig.MAX_PARTICLES} never exceeds this. */
	private static final int MAX = 1024;
	/**
	 * Bytes per instance: position, velocity, age, kind, size, block light, sky light and two spare
	 * floats, so an instance starts on an eight-byte boundary.
	 */
	private static final int BYTES = 48;
	private static final int UBO_BYTES = 208;
	private static final int UBO_SLOT = 256;
	/** How wide a droplet is at birth. */
	private static final float SIZE = (float) (FluidConfig.SPACING * 0.55);
	/** How much of that width is left at the end of a droplet's life. */
	private static final float SHRINK = 0.45F;

	private final Map<Integer, GraphicsProgram> draws = new HashMap<>();
	private final Sampler linear = new Sampler(true);
	private final VkBuf ubo = VkBuf.upload((long) Vk.FRAME_RING * UBO_SLOT, VkBuf.UNIFORM);
	private @Nullable VkBuf instances;

	/** Whether there is anything to draw, so WaterWorld can skip the whole pass. */
	public boolean wanted() {
		return !ClientFluid.isEmpty();
	}

	private GraphicsProgram draw(int colorFormat) {
		return this.draws.computeIfAbsent(colorFormat, format -> {
			GraphicsProgram.State state = new GraphicsProgram.State(format, VkTex.D32, true, false, VK10.VK_COMPARE_OP_LESS,
				GraphicsProgram.Blend.PREMULTIPLIED);
			return new GraphicsProgram("fluid_splat.vert", "fluid_splat.frag", Map.of(), state, Desc.UBO, Desc.SSBO, Desc.TEX);
		});
	}

	/** Draw the live droplets into {@code target}. {@code lightmap} is the game's lightmap image view. */
	public void record(VkCommandBuffer cb, FrameTarget target, LevelRenderState levelState, ClientLevel level, long lightmap) {
		FluidParticles particles = ClientFluid.particles();
		if (particles.isEmpty()) {
			return;
		}
		CameraRenderState camera = levelState.cameraRenderState;
		SkyRenderState sky = levelState.skyRenderState;
		Vec3 cam = camera.pos;
		int bx = Mth.floor(cam.x);
		int by = Mth.floor(cam.y);
		int bz = Mth.floor(cam.z);
		int slot = Vk.ringSlot();
		if (this.instances == null) {
			this.instances = VkBuf.upload((long) MAX * BYTES * Vk.FRAME_RING, VkBuf.STORAGE);
		}
		long base = (long) slot * MAX * BYTES;

		ByteBuffer b = this.ubo.mapped();
		int o = slot * UBO_SLOT;
		Matrix4f proj = new Matrix4f(camera.projectionMatrix);
		Matrix4f view = new Matrix4f(proj).invert().mul(WaterWorld.LEVEL_PROJECTION).mul(camera.viewRotationMatrix);
		proj.get(o, b);
		view.get(o + 64, b);
		put(b, o + 128, bx, by, bz, (float) (level.getGameTime() % 4000L) / 20.0F);
		put(b, o + 144, (float) (cam.x - bx), (float) (cam.y - by), (float) (cam.z - bz), 0.0F);
		put(b, o + 160, target.width(), target.height(), 0.02F, 0.0F);
		put(b, o + 176, 0.9F, SIZE, (float) FluidConfig.LIFETIME, 1.0F);
		Vector3f skyColor = sky.skyColor != null ? new Vector3f(sky.skyColor) : new Vector3f(0.5F, 0.6F, 0.75F);
		put(b, o + 192, skyColor.x, skyColor.y, skyColor.z, 0.0F);
		this.ubo.flush(o, UBO_BYTES);

		ByteBuffer m = this.instances.mapped();
		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
		int count = 0;
		for (int i = 0; i < particles.count() && count < MAX; i++) {
			double age = particles.age(i);
			if (age >= FluidConfig.LIFETIME) {
				continue;
			}
			float life = (float) (age / FluidConfig.LIFETIME);
			double x = particles.x(i);
			double y = particles.y(i);
			double z = particles.z(i);
			pos.set(Mth.floor(x), Mth.floor(y), Mth.floor(z));
			int at = (int) (base + (long) count * BYTES);
			put(m, at, (float) (x - bx), (float) (y - by), (float) (z - bz), (float) particles.vx(i));
			put(m, at + 16, (float) particles.vy(i), (float) particles.vz(i), life, particles.kind(i));
			put(m, at + 32, Math.max(SIZE * (1.0F - SHRINK * life), 0.02F), level.getBrightness(LightLayer.BLOCK, pos) / 15.0F,
				level.getBrightness(LightLayer.SKY, pos) / 15.0F, 0.0F);
			count++;
		}
		if (count == 0) {
			return;
		}
		this.instances.flush(base, (long) count * BYTES);

		GraphicsProgram p = this.draw(target.colorFormat());
		Vk.barrier(cb);
		GraphicsProgram.begin(cb, target.width(), target.height(), target.colorView(), null, target.depthView());
		p.bind(cb, Desc.ubo(this.ubo, o, UBO_BYTES), Desc.ssbo(this.instances, base, (long) MAX * BYTES),
			Desc.tex(lightmap, this.linear.handle));
		p.draw(cb, 6, count);
		GraphicsProgram.end(cb);
	}

	/** Release the GPU objects; they are rebuilt the next time droplets are drawn. */
	public void shutdown() {
		this.draws.values().forEach(GraphicsProgram::close);
		this.draws.clear();
		this.linear.close();
		Vk.destroyLater(this.ubo);
		if (this.instances != null) {
			Vk.destroyLater(this.instances);
			this.instances = null;
		}
	}

	@Override
	public void close() {
		this.shutdown();
	}

	private static void put(ByteBuffer b, int o, float x, float y, float z, float w) {
		b.putFloat(o, x).putFloat(o + 4, y).putFloat(o + 8, z).putFloat(o + 12, w);
	}
}
