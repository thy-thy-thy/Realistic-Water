package me.skaffy.client.perf;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import me.skaffy.RealisticWater;
import me.skaffy.client.vk.Vk;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkQueryPoolCreateInfo;

/**
 * Wall-clock timing for the GPU passes and the CPU tick work. Timestamps are written with vkCmdWriteTimestamp and
 * read two frames later without ever waiting on a fence, so profiling never stalls the render thread.
 */
public final class Perf {
	/** Marks per frame, one per pass plus the frame start. */
	private static final int MAX_MARKS = 24;

	public static boolean profiling = false;

	private static long pool;
	private static boolean poolBroken;
	private static final Map<String, Double> GPU = new HashMap<>();
	private static final Map<String, Double> CPU = new HashMap<>();
	private static final List<String> labels = new ArrayList<>();
	private static final String[][] ringLabels = new String[Vk.FRAME_RING][];
	private static final int[] ringMarks = new int[Vk.FRAME_RING];
	private static int marks;

	private Perf() {
	}

	public static void enable(boolean on) {
		profiling = on;
		if (!on) {
			return;
		}
		if (pool == 0L && !poolBroken) {
			try {
				pool = createPool();
			} catch (RuntimeException e) {
				poolBroken = true;
				RealisticWater.LOGGER.warn("Realistic Water: the GPU cannot time individual passes", e);
			}
		}
	}

	private static long createPool() {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkQueryPoolCreateInfo info = VkQueryPoolCreateInfo.calloc(stack).sType$Default().queryType(VK10.VK_QUERY_TYPE_TIMESTAMP)
				.queryCount(MAX_MARKS * Vk.FRAME_RING);
			java.nio.LongBuffer out = stack.mallocLong(1);
			Vk.check(VK10.vkCreateQueryPool(Vk.vk(), info, null, out), "vkCreateQueryPool");
			return out.get(0);
		}
	}

	public static boolean gpuTiming() {
		return profiling && pool != 0L;
	}

	/** Called once per rendered frame, before any pass. */
	public static void openFrame(VkCommandBuffer cb) {
		if (!gpuTiming()) {
			return;
		}
		labels.clear();
		marks = 1;
		write(cb, 0);
	}

	/** Ends the pass that just ran; the gap since the previous mark is that pass's GPU time. */
	public static void mark(VkCommandBuffer cb, String label) {
		if (!gpuTiming() || marks >= MAX_MARKS) {
			return;
		}
		write(cb, marks);
		labels.add(label);
		marks++;
	}

	public static void closeFrame(VkCommandBuffer cb) {
		if (!gpuTiming()) {
			return;
		}
		int slot = Vk.ringSlot();
		ringLabels[slot] = labels.toArray(new String[0]);
		ringMarks[slot] = marks;
	}

	private static void write(VkCommandBuffer cb, int index) {
		VK10.vkCmdWriteTimestamp(cb, VK10.VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, pool, Vk.ringSlot() * MAX_MARKS + index);
	}

	/** Reads the timestamps written two frames ago; unfinished frames are skipped instead of waited for. */
	public static void collect() {
		if (!gpuTiming()) {
			return;
		}
		long target = Vk.frame() - 2;
		if (target < 0L) {
			return;
		}
		int slot = (int) (target % Vk.FRAME_RING);
		int count = ringMarks[slot];
		if (count < 2) {
			return;
		}
		String[] names = ringLabels[slot];
		if (names == null || names.length < count - 1) {
			return;
		}
		try (MemoryStack stack = MemoryStack.stackPush()) {
			java.nio.LongBuffer out = stack.mallocLong(count);
			int result = VK10.vkGetQueryPoolResults(Vk.vk(), pool, slot * MAX_MARKS, count, out, 8L,
				VK10.VK_QUERY_RESULT_64_BIT);
			if (result != VK10.VK_SUCCESS) {
				return;
			}
			for (int i = 1; i < count; i++) {
				double ms = (out.get(i) - out.get(i - 1)) / 1_000_000.0;
				if (ms < 0.0) {
					continue;
				}
				GPU.merge(names[i - 1], ms, (old, now) -> old * 0.6 + now * 0.4);
			}
		} catch (RuntimeException e) {
			poolBroken = true;
		}
	}

	public static void cpu(String label, double ms) {
		if (!profiling) {
			return;
		}
		CPU.merge(label, ms, (old, now) -> old * 0.6 + now * 0.4);
	}

	/** Runs the given work and records how long it took, when profiling is on. */
	public static void time(String label, Runnable work) {
		if (!profiling) {
			work.run();
			return;
		}
		long start = System.nanoTime();
		work.run();
		cpu(label, (System.nanoTime() - start) / 1_000_000.0);
	}

	public static Map<String, Double> gpuValues() {
		return new HashMap<>(GPU);
	}

	public static Map<String, Double> cpuValues() {
		return new HashMap<>(CPU);
	}

	public static String gpuReport() {
		return format(GPU);
	}

	public static String cpuReport() {
		return format(CPU);
	}

	public static String format(Map<String, Double> values) {
		if (values.isEmpty()) {
			return "nothing measured";
		}
		StringBuilder sb = new StringBuilder();
		values.entrySet().stream().sorted(Map.Entry.<String, Double>comparingByValue().reversed()).forEach(e -> sb
			.append(String.format("%s %.2f ms%n", e.getKey(), e.getValue())));
		return sb.toString();
	}

	public static void reset() {
		GPU.clear();
		CPU.clear();
	}

	/** The graphics card this game is running on, for the benchmark report. */
	public static String adapterName() {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			org.lwjgl.vulkan.VkPhysicalDeviceProperties basic = org.lwjgl.vulkan.VkPhysicalDeviceProperties.calloc(stack);
			VK10.vkGetPhysicalDeviceProperties(Vk.vk().getPhysicalDevice(), basic);
			int api = basic.apiVersion();
			return String.format("%s (Vulkan %d.%d)", basic.deviceName(), VK10.VK_API_VERSION_MAJOR(api),
				VK10.VK_API_VERSION_MINOR(api));
		} catch (RuntimeException e) {
			return "unknown graphics adapter";
		}
	}
}
