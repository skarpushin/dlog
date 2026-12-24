package org.dlog.resilience;

/**
 * Implements the pure decision logic of the {@code throughput} mode's rate governor.
 *
 * <p>The governor adapts a shared target production rate from per-window saturation samples. A
 * clean window means there is headroom, so the rate probes upward by {@link #PROBE_FACTOR}; a
 * saturated window means the pipeline cannot keep up, so the rate backs off by {@link
 * #BACKOFF_FACTOR}, floored at the configured minimum rate.
 *
 * <p>Discarded events in the window, a pending appender queue above half its threshold, in-flight
 * writes at the Netty sender filling at least half its bound, or a delta of asynchronous write
 * failures signal saturation. While the write budget is full the appender holds events back instead
 * of provoking sender rejections, so a rising pending queue is genuine backpressure. A
 * write-failure delta is typically a reconnect blip. Only the first three signals are rate signals;
 * a write-failure-only window backs off but never confirms a ceiling.
 *
 * <p>The run ends when a rate ceiling is found. Two independent rules declare it:
 *
 * <ul>
 *   <li><b>reproduced ceiling</b>, where a rate-driven saturation recurs after clean windows in
 *       between and the peak sustained dispatch rate did not improve beyond the {@link
 *       #PEAK_IMPROVEMENT_TOLERANCE} jitter tolerance compared with the previous saturation cycle,
 *       which means probing reached the same ceiling twice;
 *   <li><b>unreachable minimum</b>, where the rate is pinned at the minimum for {@link
 *       #MIN_RATE_FLOOR_SATURATED_WINDOWS} consecutive rate-saturated windows, which means the
 *       pipeline cannot absorb even the minimum rate.
 * </ul>
 *
 * <p>Once the ceiling is declared the governor freezes: further samples change nothing, and the
 * caller is expected to stop the run. Instances are not thread-safe; the throughput runner uses one
 * instance from its single governor thread, with fields read afterwards by the summary printer, so
 * all state is volatile.
 */
public class ThroughputGovernor {
  static final double BACKOFF_FACTOR = 0.5;
  static final double PROBE_FACTOR = 1.25;

  /**
   * The in-flight write count at the sender that counts as saturation, which is half of {@code
   * LogEventSenderNettyImpl.MAX_OUTSTANDING_WRITES} (1024). Past this level the appender throttles
   * dispatch down to the sender's remaining capacity, so observing it means the pipeline is
   * genuinely backpressured rather than merely noisy.
   */
  static final int SATURATING_OUTSTANDING_WRITES = 512;

  /**
   * Relative tolerance under which two saturation-cycle peaks count as the same ceiling, absorbing
   * measurement jitter so convergence is guaranteed while genuine improvement keeps the probe
   * going.
   */
  static final double PEAK_IMPROVEMENT_TOLERANCE = 0.05;

  /**
   * The number of consecutive rate-saturated windows at the minimum rate after which the governor
   * declares an unreachable floor.
   */
  static final int MIN_RATE_FLOOR_SATURATED_WINDOWS = 3;

  private final double minRateEps;
  private final long pendingHalfThreshold;

  private volatile double targetRateEps;
  private volatile double peakSustainedRateEps;
  private volatile double peakAtLastRateSaturation;
  private volatile boolean cleanWindowSinceRateSaturation;
  private volatile int saturatedWindowsAtMinRate;
  private volatile boolean ceilingFound;
  private volatile String ceilingReason;

  /**
   * Constructs the governor with the initial rate, the minimum rate and the pending-queue
   * saturation threshold.
   *
   * @param startRateEps initial shared production rate
   * @param minRateEps lower bound for the auto-tuned rate
   * @param pendingHalfThreshold pending-queue level that counts as saturation (half of the
   *     appender's pending threshold)
   */
  public ThroughputGovernor(double startRateEps, double minRateEps, long pendingHalfThreshold) {
    this.targetRateEps = startRateEps;
    this.minRateEps = minRateEps;
    this.pendingHalfThreshold = pendingHalfThreshold;
  }

  /**
   * Feeds one sampled window into the governor and updates the target rate and ceiling state.
   *
   * @param dispatchRateEps events per second dispatched by the appender during the window
   * @param windowDiscards events the appender discarded during the window
   * @param pending events currently awaiting dispatch in the appender queue
   * @param outstandingWrites writes currently in flight at the Netty sender
   * @param writeFailuresDelta asynchronous write failures observed during the window
   */
  public void onWindow(
      double dispatchRateEps,
      long windowDiscards,
      long pending,
      int outstandingWrites,
      long writeFailuresDelta) {
    if (ceilingFound) {
      return;
    }

    boolean rateSaturated =
        windowDiscards > 0
            || pending > pendingHalfThreshold
            || outstandingWrites >= SATURATING_OUTSTANDING_WRITES;
    boolean saturated = rateSaturated || writeFailuresDelta > 0;

    if (!saturated) {
      cleanWindowSinceRateSaturation = true;
      saturatedWindowsAtMinRate = 0;
      if (dispatchRateEps > peakSustainedRateEps) {
        peakSustainedRateEps = dispatchRateEps;
      }
      targetRateEps = targetRateEps * PROBE_FACTOR;
      return;
    }

    targetRateEps = Math.max(minRateEps, targetRateEps * BACKOFF_FACTOR);
    if (rateSaturated) {
      if (cleanWindowSinceRateSaturation) {
        // A fresh probe cycle reached saturation again; compare the measured peak with the
        // previous cycle to detect that probing keeps hitting the same ceiling.
        if (peakAtLastRateSaturation > 0
            && peakSustainedRateEps > 0
            && peakSustainedRateEps
                <= peakAtLastRateSaturation * (1.0 + PEAK_IMPROVEMENT_TOLERANCE)) {
          ceilingFound = true;
          ceilingReason =
              String.format(
                  "saturated again at a %.0f eps peak after probing from the previous %.0f eps"
                      + " peak, no improvement",
                  peakSustainedRateEps, peakAtLastRateSaturation);
          return;
        }
        peakAtLastRateSaturation = peakSustainedRateEps;
        cleanWindowSinceRateSaturation = false;
      }
      if (targetRateEps <= minRateEps) {
        saturatedWindowsAtMinRate++;
        if (saturatedWindowsAtMinRate >= MIN_RATE_FLOOR_SATURATED_WINDOWS) {
          ceilingFound = true;
          ceilingReason =
              String.format("pipeline cannot absorb even the minimum rate of %.0f eps", minRateEps);
        }
      } else {
        saturatedWindowsAtMinRate = 0;
      }
    }
  }

  /** Returns the production rate the workers should be paced at right now. */
  public double getTargetRateEps() {
    return targetRateEps;
  }

  /**
   * Returns the peak dispatch rate observed in a discard-free window: the measured maximum
   * end-to-end throughput.
   */
  public double getPeakSustainedRateEps() {
    return peakSustainedRateEps;
  }

  /** Returns whether a rate ceiling was found and the run should stop. */
  public boolean isCeilingFound() {
    return ceilingFound;
  }

  /** Returns the human-readable reason the ceiling was declared, or {@code null} if not found. */
  public String getCeilingReason() {
    return ceilingReason;
  }
}
