package dev.itsdropper.vantaboost.vulkan.mc;

import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Low-overhead terrain path diagnostics. One summary is emitted for every 2,000
 * Sodium terrain batches, so a normal latest.log contains actionable path data
 * without requiring JVM arguments or per-frame log spam.
 */
final class TerrainDiagnostics {
	private static final Logger LOGGER = LoggerFactory.getLogger("vantaboost-vulkan");
	private static final int REPORT_INTERVAL = 2_000;
	// Counted by identity so that recording a draw allocates nothing: reasons are almost all literals.
	private static final Map<String, int[]> MESH_REASONS = new IdentityHashMap<>();
	private static final Map<String, int[]> INDEXED_REASONS = new IdentityHashMap<>();
	private static long batches;
	private static long draws;
	private static long meshBatches;
	private static long indexedBatches;
	private static int firstGroup, dispatchCount, totalTaskGroups = -1;
	private static long drawRange, regionRange, regionGroupRange;

	private TerrainDiagnostics() {}

	static void record(String path, String reason, int drawCount) {
		batches++;
		draws += Math.max(0, drawCount);
		boolean mesh = "gpu_mesh".equals(path);
		if (mesh) meshBatches++;
		else indexedBatches++;
		Map<String, int[]> reasons = mesh ? MESH_REASONS : INDEXED_REASONS;
		int[] count = reasons.get(reason);
		if (count == null) reasons.put(reason, count = new int[1]);
		count[0]++;
		if (batches >= REPORT_INTERVAL) {
			LOGGER.info("Terrain diagnostics (last {} Sodium batches): path=GPU mesh {} batches, indexed {} batches; {} submitted section draws; reasons={}",
					batches, meshBatches, indexedBatches, draws, drainReasons());
			batches = 0;
			draws = 0;
			meshBatches = 0;
			indexedBatches = 0;
		}
	}

	/** The counts since the last call, by "path:reason"; clears them. */
	static Map<String, Integer> drainReasons() {
		Map<String, Integer> totals = new LinkedHashMap<>();
		MESH_REASONS.forEach((reason, count) -> totals.merge("gpu_mesh:" + reason, count[0], Integer::sum));
		INDEXED_REASONS.forEach((reason, count) -> totals.merge("indexed:" + reason, count[0], Integer::sum));
		MESH_REASONS.clear();
		INDEXED_REASONS.clear();
		return totals;
	}

	static void recordMeshDispatch(int first, int count, int total, long draws, long regions, long regionGroups) {
		firstGroup = first;
		dispatchCount = count;
		totalTaskGroups = total;
		drawRange = draws;
		regionRange = regions;
		regionGroupRange = regionGroups;
	}

	/** Formatted only when a log line needs it. */
	static String lastMeshDispatch() {
		if (totalTaskGroups < 0) return "none";
		return "firstTaskGroup=" + firstGroup + ", dispatchXYZ=" + dispatchCount + "x1x1"
				+ ", totalTaskGroups=" + totalTaskGroups + ", drawBufferRange=" + drawRange
				+ ", regionBufferRange=" + regionRange + ", regionGroupBufferRange=" + regionGroupRange;
	}

	static void deviceLost(String context) {
		LOGGER.error("Vulkan DEVICE LOST: {}; last GPU mesh dispatch: {}", context, lastMeshDispatch());
	}

	static void failure(Throwable failure) {
		LOGGER.error("Unhandled exception while submitting Sodium terrain to VantaBoost Vulkan", failure);
	}
}
