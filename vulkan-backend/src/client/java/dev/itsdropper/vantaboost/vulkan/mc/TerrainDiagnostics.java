package dev.itsdropper.vantaboost.vulkan.mc;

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
	private static final Map<String, Integer> REASONS = new LinkedHashMap<>();
	private static long batches;
	private static long draws;
	private static long meshBatches;
	private static long indexedBatches;
	private static volatile String lastMeshDispatch = "none";

	private TerrainDiagnostics() {}

	static void record(String path, String reason, int drawCount) {
		batches++;
		draws += Math.max(0, drawCount);
		if ("gpu_mesh".equals(path)) meshBatches++;
		else if ("indexed".equals(path)) indexedBatches++;
		REASONS.merge(path + ":" + reason, 1, Integer::sum);
		if (batches >= REPORT_INTERVAL) {
			LOGGER.info("Terrain diagnostics (last {} Sodium batches): path=GPU mesh {} batches, indexed {} batches; {} submitted section draws; reasons={}",
					batches, meshBatches, indexedBatches, draws, REASONS);
			batches = 0;
			draws = 0;
			meshBatches = 0;
			indexedBatches = 0;
			REASONS.clear();
		}
	}

	static void recordMeshDispatch(int firstGroup, int dispatchCount, int totalTaskGroups, long drawRange, long regionRange, long regionGroupRange) {
		lastMeshDispatch = "firstTaskGroup=" + firstGroup + ", dispatchXYZ=" + dispatchCount + "x1x1"
				+ ", totalTaskGroups=" + totalTaskGroups + ", drawBufferRange=" + drawRange
				+ ", regionBufferRange=" + regionRange + ", regionGroupBufferRange=" + regionGroupRange;
	}

	static String lastMeshDispatch() {
		return lastMeshDispatch;
	}

	static void deviceLost(String context) {
		LOGGER.error("Vulkan DEVICE LOST: {}; last GPU mesh dispatch: {}", context, lastMeshDispatch);
	}

	static void failure(Throwable failure) {
		LOGGER.error("Unhandled exception while submitting Sodium terrain to VantaBoost Vulkan", failure);
	}
}
