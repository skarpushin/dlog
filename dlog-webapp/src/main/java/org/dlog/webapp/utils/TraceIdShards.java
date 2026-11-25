package org.dlog.webapp.utils;

/**
 * Calculates the persistence shard index for a trace id.
 *
 * <p>All sharded persistence components (span/DB persistence and file-based line storage) must map
 * a trace id to the same shard so that every event of one trace is handled by exactly one worker.
 * The mapping is plain modular arithmetic on the trace id hash, so shards can be added or removed
 * only by rebuilding all in-flight state; this is acceptable because shards are configured per
 * deployment, not changed at runtime.
 */
public final class TraceIdShards {
  private TraceIdShards() {}

  /**
   * Returns the shard index for the given trace id.
   *
   * @param traceId trace id to map; {@code null} is mapped to the first shard
   * @param shards total number of shards; must be positive
   * @return shard index in range {@code 0..shards-1}
   */
  public static int shardFor(String traceId, int shards) {
    if (shards <= 1) {
      return 0;
    }
    if (traceId == null) {
      return 0;
    }
    return Math.floorMod(traceId.hashCode(), shards);
  }
}
