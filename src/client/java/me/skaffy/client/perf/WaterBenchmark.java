package me.skaffy.client.perf;

import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import me.skaffy.RealisticWater;
import me.skaffy.client.fire.FireWorld;
import me.skaffy.client.water.PerformanceMode;
import me.skaffy.client.water.WaterSettings;
import me.skaffy.client.water.WaterWorld;
import org.jspecify.annotations.Nullable;

/**
 * Runs the built-in performance presets back to back for a short window, measures the frame rate and the per-pass
 * timings, then keeps the best preset that still reaches the requested frame rate.
 */
public final class WaterBenchmark {
	public static final int DEFAULT_TARGET = 120;
	private static final long WINDOW_NANOS = 12_000_000_000L;
	/** Rebuilding the simulation for a new preset stalls the first frames; ignore them. */
	private static final long SETTLE_NANOS = 2_500_000_000L;
	private static final int WARMUP_FRAMES = 20;

	private record Variant(String name, int mode, Map<String, String> extra) {
	}

	/** Ordered from the most expensive and prettiest to the fastest. */
	private static final List<Variant> VARIANTS = List.of(
		new Variant("Baseline/High", 3, Map.of()),
		new Variant("Balanced", 2, Map.of()),
		new Variant("FlowCraft-Fast", 1, Map.of("surfaceDepthCap", "3")),
		new Variant("Balanced without the normal blur", 2, Map.of("normalSmoothing", "0.0")),
		new Variant("Balanced with low particle density", 2, Map.of("particleDensity", "Low")),
		new Variant("Balanced with short fire and foliage range", 2,
			Map.of("fireRange", "16", "fireParticleRange", "16", "grassRadius", "16", "treeLeafRadius", "16", "kelpRadius", "16")),
		new Variant("Balanced with a surface depth cap of 3", 2, Map.of("surfaceDepthCap", "3")));

	private record Result(Variant variant, double avgFps, double lowOnePercent, Map<String, Double> gpu, Map<String, Double> cpu) {
	}

	private static @Nullable WaterBenchmark current;

	private final FabricClientCommandSource source;
	private final int targetFps;
	private final Map<String, Object> savedSettings = new HashMap<>();
	private final List<Result> results = new ArrayList<>();
	private final List<Long> frameNanos = new ArrayList<>();
	private int index;
	private long windowStart;
	private long lastFrame;
	private long settleUntil;
	private int warmup;

	private WaterBenchmark(FabricClientCommandSource source, int targetFps) {
		this.source = source;
		this.targetFps = targetFps;
		for (Map.Entry<String, Field> e : WaterSettings.fields().entrySet()) {
			try {
				this.savedSettings.put(e.getKey(), e.getValue().get(null));
			} catch (IllegalAccessException ignored) {
			}
		}
		Perf.enable(true);
		Perf.reset();
		this.beginVariant();
		this.source.sendFeedback(Component.literal("Benchmarking " + VARIANTS.size() + " settings for " + WINDOW_NANOS / 1_000_000_000L
			+ " seconds each, aiming for " + targetFps + " fps. Stay where you are and keep looking at the same scene."));
	}

	public static boolean running() {
		return current != null;
	}

	public static void start(FabricClientCommandSource source, int targetFps) {
		if (current != null) {
			source.sendFeedback(Component.literal("A benchmark is already running; use /water benchmark stop to cancel it"));
			return;
		}
		if (Minecraft.getInstance().level == null) {
			source.sendFeedback(Component.literal("Join a world first: the benchmark measures the scene you are standing in"));
			return;
		}
		current = new WaterBenchmark(source, targetFps);
	}

	public static void stop(FabricClientCommandSource source) {
		WaterBenchmark b = current;
		if (b == null) {
			source.sendFeedback(Component.literal("No benchmark running"));
			return;
		}
		current = null;
		b.restore();
		source.sendFeedback(Component.literal("Benchmark cancelled; your settings are back the way they were"));
	}

	/** Called once per rendered frame. */
	public static void frame() {
		WaterBenchmark b = current;
		if (b == null) {
			return;
		}
		long now = System.nanoTime();
		if (b.lastFrame != 0L) {
			long dt = now - b.lastFrame;
			if (dt > 0L && dt < 1_000_000_000L) {
				if (b.warmup > 0) {
					b.warmup--;
				} else {
					b.frameNanos.add(dt);
				}
			}
		}
		b.lastFrame = now;
		if (now < b.settleUntil) {
			return;
		}
		if (b.windowStart == 0L) {
			b.windowStart = now;
		} else if (now - b.windowStart >= WINDOW_NANOS) {
			b.finishVariant(now);
		}
	}

	private void beginVariant() {
		Variant variant = VARIANTS.get(this.index);
		try {
			setRaw("performanceMode", String.valueOf(variant.mode()));
			for (String name : PerformanceMode.controlledSettings()) {
				String value = PerformanceMode.presetValue(variant.mode(), name);
				if (value != null) {
					setRaw(name, value);
				}
			}
			for (Map.Entry<String, String> e : variant.extra().entrySet()) {
				setRaw(e.getKey(), e.getValue());
			}
		} catch (ReflectiveOperationException e) {
			RealisticWater.LOGGER.warn("Benchmark couldn't apply {}", variant.name(), e);
		}
		this.frameNanos.clear();
		this.warmup = WARMUP_FRAMES;
		this.windowStart = 0L;
		this.lastFrame = 0L;
		this.settleUntil = System.nanoTime() + SETTLE_NANOS;
		Perf.reset();
		WaterWorld.get().reload(Minecraft.getInstance().level);
		this.source.sendFeedback(Component.literal("Testing " + variant.name() + "..."));
	}

	private void finishVariant(long now) {
		Variant variant = VARIANTS.get(this.index);
		if (this.frameNanos.isEmpty()) {
			this.results.add(new Result(variant, 0.0, 0.0, Perf.gpuValues(), Perf.cpuValues()));
		} else {
			long total = 0L;
			for (long dt : this.frameNanos) {
				total += dt;
			}
			double avg = 1_000_000_000.0 * this.frameNanos.size() / total;
			List<Long> sorted = new ArrayList<>(this.frameNanos);
			sorted.sort(Long::compareTo);
			int worst = Math.max(1, sorted.size() / 100);
			long slow = 0L;
			for (int i = sorted.size() - worst; i < sorted.size(); i++) {
				slow += sorted.get(i);
			}
			double low = 1_000_000_000.0 * worst / slow;
			this.results.add(new Result(variant, avg, low, Perf.gpuValues(), Perf.cpuValues()));
		}
		this.index++;
		if (this.index >= VARIANTS.size()) {
			finish();
		} else {
			beginVariant();
		}
	}

	private void finish() {
		Result winner = null;
		for (Result r : this.results) {
			if (r.avgFps() >= this.targetFps) {
				winner = r;
				break;
			}
		}
		if (winner == null) {
			for (Result r : this.results) {
				if (winner == null || r.avgFps() > winner.avgFps()) {
					winner = r;
				}
			}
		}
		java.util.Set<String> keep = new java.util.HashSet<>();
		if (winner != null) {
			keep.addAll(winner.variant().extra().keySet());
			for (String name : PerformanceMode.controlledSettings()) {
				if (PerformanceMode.presetValue(winner.variant().mode(), name) != null) {
					keep.add(name);
				}
			}
			try {
				setRaw("performanceMode", String.valueOf(winner.variant().mode()));
				for (String name : PerformanceMode.controlledSettings()) {
					String value = PerformanceMode.presetValue(winner.variant().mode(), name);
					if (value != null) {
						setRaw(name, value);
					}
				}
				for (Map.Entry<String, String> e : winner.variant().extra().entrySet()) {
					setRaw(e.getKey(), e.getValue());
				}
			} catch (ReflectiveOperationException e) {
				RealisticWater.LOGGER.warn("Benchmark couldn't apply the winning settings", e);
			}
		}
		this.restoreExceptApplied(keep);
		WaterSettings.save();
		Path report = writeReport(winner);
		current = null;
		if (winner == null) {
			this.source.sendFeedback(Component.literal("Benchmark found nothing measurable"));
			return;
		}
		boolean met = winner.avgFps() >= this.targetFps;
		this.source.sendFeedback(Component.literal((met ? "Applied " : "No preset reached " + this.targetFps + " fps, so applied the fastest: ")
			+ winner.variant().name() + String.format(" at %.0f fps (1%% low %.0f)", winner.avgFps(), winner.lowOnePercent())));
		this.source.sendFeedback(Component.literal("Report: " + report));
	}

	private void restore() {
		restoreExceptApplied(java.util.Set.of());
		WaterSettings.save();
	}

	/** Puts every setting back, except the ones the winning preset intentionally keeps. */
	private void restoreExceptApplied(java.util.Set<String> keep) {
		for (Map.Entry<String, Object> e : this.savedSettings.entrySet()) {
			if (keep.contains(e.getKey())) {
				continue;
			}
			Field f = WaterSettings.fields().get(e.getKey());
			if (f == null) {
				continue;
			}
			try {
				f.set(null, e.getValue());
			} catch (ReflectiveOperationException ignored) {
			}
		}
	}

	private static void setRaw(String name, String value) throws ReflectiveOperationException {
		Field f = WaterSettings.fields().get(name);
		if (f == null) {
			throw new NoSuchFieldException(name);
		}
		Class<?> t = f.getType();
		if (t == int.class) {
			f.setInt(null, Integer.parseInt(value));
		} else if (t == float.class) {
			f.setFloat(null, Float.parseFloat(value));
		} else if (t == boolean.class) {
			f.setBoolean(null, Boolean.parseBoolean(value));
		} else {
			f.set(null, value.equals("-") ? "" : value);
		}
	}

	private Path writeReport(@Nullable Result winner) {
		String stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd-HH-mm-ss"));
		Path dir = FabricLoader.getInstance().getConfigDir().resolve("realistic-water").resolve("benchmarks");
		Path file = dir.resolve("benchmark-" + stamp + ".md");
		StringBuilder sb = new StringBuilder();
		sb.append("# Realistic Water benchmark\n\n");
		sb.append("- Target: ").append(this.targetFps).append(" fps\n");
		sb.append("- Graphics: ").append(Perf.adapterName()).append("\n");
		sb.append("- System: ").append(System.getProperty("os.name")).append(" ").append(System.getProperty("os.version"))
			.append(", Java ").append(System.getProperty("java.version")).append(", ").append(Runtime.getRuntime().availableProcessors())
			.append(" processor cores\n");
		sb.append("- Memory: ").append(Runtime.getRuntime().maxMemory() / (1024L * 1024L)).append(" MiB available to the game\n");
		sb.append("- Simulated world: ").append(WaterWorld.get().statsLine()).append("\n");
		sb.append("- Fire: ").append(FireWorld.get().statsLine()).append("\n\n");
		sb.append("| settings | average fps | 1% low fps | meets target |\n| --- | --- | --- | --- |\n");
		for (Result r : this.results) {
			sb.append("| ").append(r.variant().name()).append(" | ").append(String.format("%.0f", r.avgFps())).append(" | ")
				.append(String.format("%.0f", r.lowOnePercent())).append(" | ").append(r.avgFps() >= this.targetFps ? "yes" : "no")
				.append(" |\n");
		}
		sb.append("\n## Timings during the winning run\n\n");
		if (winner != null) {
			sb.append("GPU passes:\n\n```\n").append(Perf.format(winner.gpu())).append("\n```\n\n");
			sb.append("CPU tick work:\n\n```\n").append(Perf.format(winner.cpu())).append("\n```\n\n");
			sb.append("Applied: ").append(describe(winner.variant())).append("\n");
		}
		try {
			Files.createDirectories(dir);
			Files.writeString(file, sb.toString());
		} catch (java.io.IOException e) {
			RealisticWater.LOGGER.warn("Couldn't write the benchmark report", e);
			this.source.sendFeedback(Component.literal("Couldn't write the benchmark report: " + e.getMessage()));
		}
		return file;
	}

	private static String describe(Variant variant) {
		StringBuilder sb = new StringBuilder("Performance mode ").append(PerformanceMode.label(variant.mode()));
		for (Map.Entry<String, String> e : variant.extra().entrySet()) {
			sb.append(", ").append(e.getKey()).append("=").append(e.getValue());
		}
		return sb.toString();
	}
}
