package me.skaffy.client.soft;

import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import me.skaffy.client.compat.FrameTarget;
import me.skaffy.client.vk.Desc;
import me.skaffy.client.vk.GraphicsProgram;
import me.skaffy.client.vk.Sampler;
import me.skaffy.client.vk.Vk;
import me.skaffy.client.vk.VkBuf;
import me.skaffy.client.vk.VkTex;
import me.skaffy.client.water.WaterWorld;
import me.skaffy.physics.SoftBody;
import me.skaffy.physics.SoftBodyConfig;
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
 * Draws the squishy blobs as camera-facing quads, one instance per lattice node. The positions are kept
 * relative to the camera's block so they stay accurate far from the origin, and every node carries its
 * own light levels so a blob in a dark cave is not lit like one in daylight.
 *
 * <p>Nodes are uploaded every frame from {@link ClientSoft}; a blob whose life has run out is simply not
 * written, and the batch is capped, so an overfull lattice is skipped rather than overflowing the buffer.
 */
public final class SoftSplats implements AutoCloseable {
	/** Nodes in one batch: {@code SoftBodyConfig.MAX_NODES} per blob for a handful of blobs at once. */
	private static final int MAX = 1024;
	/**
	 * Bytes per instance: position, velocity, age, kind, size, block light, sky light and two spare
	 * floats, so an instance starts on an eight-byte boundary.
	 */
	private static final int BYTES = 48;
	private static final int UBO_BYTES = 208;
	private static final int UBO_SLOT = 256;
	/** How wide a node is at birth. */
	private static final float SIZE = (float) (SoftBodyConfig.SPACING * SoftBodyConfig.NODE_RADIUS);
	/** How much of that width is left at the end of a blob's life. */
	private static final float SHRINK = 0.25F;
	/** How visible a fresh blob is; jelly is translucent, so it never goes fully opaque. */
	private static final float OPACITY = 0.75F;
	/** A blob's life in ticks, matching {@code ClientSoft}'s eviction. */
	private static final float LIFE = 160.0F;

	private final Map<Integer, GraphicsProgram> draws = new HashMap<>();
	private final Sampler linear = new Sampler(true);
	private final VkBuf ubo = VkBuf.upload((long) Vk.FRAME_RING * UBO_SLOT, VkBuf.UNIFORM);
	private @Nullable VkBuf instances;

	/** Whether there is anything to draw, so WaterWorld can skip the whole pass. */
	public boolean wanted() {
		return !ClientSoft.isEmpty();
	}

	private GraphicsProgram draw(int colorFormat) {
		return this.draws.computeIfAbsent(colorFormat, format -> {
			GraphicsProgram.State state = new GraphicsProgram.State(format, VkTex.D32, true, false, VK10.VK_COMPARE_OP_LESS,
				GraphicsProgram.Blend.PREMULTIPLIED);
			return new GraphicsProgram("jelly_splat.vert", "jelly_splat.frag", Map.of(), state, Desc.UBO, Desc.SSBO, Desc.TEX);
		});
	}

	/** Draw the live nodes into {@code target}. {@code lightmap} is the game's lightmap image view. */
	public void record(VkCommandBuffer cb, FrameTarget target, LevelRenderState levelState, ClientLevel level, long lightmap) {
		List<ClientSoft.Blob> blobs = ClientSoft.blobs();
		if (blobs.isEmpty()) {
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
		put(b, o + 176, OPACITY, SIZE, LIFE, 1.0F);
		Vector3f skyColor = sky.skyColor != null ? new Vector3f(sky.skyColor) : new Vector3f(0.5F, 0.6F, 0.75F);
		put(b, o + 192, skyColor.x, skyColor.y, skyColor.z, 0.0F);
		this.ubo.flush(o, UBO_BYTES);

		ByteBuffer m = this.instances.mapped();
		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
		int count = 0;
		for (ClientSoft.Blob blob : blobs) {
			float life = Mth.clamp(blob.age() / LIFE, 0.0F, 1.0F);
			SoftBody body = blob.body();
			for (int i = 0; i < body.count() && count < MAX; i++) {
				double x = body.x(i);
				double y = body.y(i);
				double z = body.z(i);
				pos.set(Mth.floor(x), Mth.floor(y), Mth.floor(z));
				int at = (int) (base + (long) count * BYTES);
				put(m, at, (float) (x - bx), (float) (y - by), (float) (z - bz), (float) body.velocityX(i));
				put(m, at + 16, (float) body.velocityY(i), (float) body.velocityZ(i), life, blob.kind());
				put(m, at + 32, Math.max(SIZE * (1.0F - SHRINK * life), 0.02F), level.getBrightness(LightLayer.BLOCK, pos) / 15.0F,
					level.getBrightness(LightLayer.SKY, pos) / 15.0F, 0.0F);
				count++;
			}
			if (count >= MAX) {
				break;
			}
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

	/** Release the GPU objects; they are rebuilt the next time blobs are drawn. */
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
