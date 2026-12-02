package me.skaffy.client.rt;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import java.nio.file.Files;
import java.nio.file.Path;
import me.skaffy.RealisticWater;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.commands.CommandBuildContext;
import net.minecraft.network.chat.Component;
import net.minecraft.world.phys.Vec3;

/**
 * Client command {@code /pathtrace [samples]}.
 *
 * <p>Builds a path-tracing scene from the blocks around the player (see {@link McSceneBuilder}), traces
 * it on a background thread with the CPU path tracer and saves the result to
 * {@code screenshots/pathtrace-<time>.png}. The game keeps running while the image is rendered.
 */
public final class PathTraceCommand {
	private static final int WIDTH = 640;
	private static final int HEIGHT = 360;
	private static final int DEFAULT_SAMPLES = 16;
	private static final int MAX_BOUNCES = 6;

	private PathTraceCommand() {
	}

	public static void register(CommandDispatcher<FabricClientCommandSource> dispatcher, CommandBuildContext context) {
		dispatcher.register(ClientCommands.literal("pathtrace")
			.executes(ctx -> render(DEFAULT_SAMPLES))
			.then(ClientCommands.argument("samples", IntegerArgumentType.integer(1, 512))
				.executes(ctx -> render(IntegerArgumentType.getInteger(ctx, "samples")))));
	}

	private static int render(int samples) {
		Minecraft mc = Minecraft.getInstance();
		ClientLevel level = mc.level;
		LocalPlayer player = mc.player;
		if (level == null || player == null) {
			if (player != null) {
				player.sendSystemMessage(Component.literal("[Realistic Water] No world to path trace yet."));
			}
			return 0;
		}

		int requestedSamples = Math.clamp(samples, 1, 512);
		Vec3 eye = player.getEyePosition(1.0F);
		Vec3 forward = player.getViewVector(1.0F);

		Scene scene;
		try {
			scene = McSceneBuilder.build(level, eye, 20, 12);
		} catch (RuntimeException e) {
			RealisticWater.LOGGER.error("Could not build the path tracing scene", e);
			player.sendSystemMessage(Component.literal("[Realistic Water] Path tracing scene build failed: " + e));
			return 0;
		}

		Camera camera = new Camera(
			eye.x, eye.y, eye.z,
			eye.x + forward.x, eye.y + forward.y, eye.z + forward.z,
			0.0, 1.0, 0.0,
			70.0);

		player.sendSystemMessage(Component.literal("[Realistic Water] Path tracing "
			+ scene.triangleCount() + " triangles at " + WIDTH + "x" + HEIGHT + ", " + requestedSamples
			+ " samples/pixel. This runs in the background..."));

		Thread worker = new Thread(() -> {
			PathTracer tracer = null;
			try {
				tracer = new PathTracer(scene, WIDTH, HEIGHT);
				tracer.setMaxBounces(MAX_BOUNCES);
				tracer.render(camera, requestedSamples, 0x5EEDL);
				Path directory = mc.gameDirectory.toPath().resolve("screenshots");
				Files.createDirectories(directory);
				Path file = directory.resolve("pathtrace-" + System.currentTimeMillis() + ".png");
				tracer.writePng(file);
				Path saved = file;
				mc.execute(() -> {
					if (mc.player != null) {
						mc.player.sendSystemMessage(Component.literal(
							"[Realistic Water] Path trace saved to " + saved.toAbsolutePath()));
					}
				});
			} catch (Throwable e) {
				RealisticWater.LOGGER.error("Path tracing failed", e);
				mc.execute(() -> {
					if (mc.player != null) {
						mc.player.sendSystemMessage(Component.literal("[Realistic Water] Path tracing failed: " + e));
					}
				});
			} finally {
				if (tracer != null) {
					tracer.close();
				}
			}
		}, "realistic-water-pathtracer");
		worker.setDaemon(true);
		worker.start();
		return 1;
	}
}
