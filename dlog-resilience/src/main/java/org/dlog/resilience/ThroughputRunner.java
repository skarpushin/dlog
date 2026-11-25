package org.dlog.resilience;

import com.google.common.util.concurrent.RateLimiter;
import java.io.IOException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.dlog.client.appender.log4j2.DLogAppender;

/**
 * Orchestrates a {@code throughput} run: paced workers, a rate governor, and a summary.
 *
 * <p>Unlike {@link GenerationRunner}, which produces at full speed to exercise queueing and
 * discards, this runner throttles the shared event production rate and continuously adapts it to
 * find the maximum event rate the end-to-end pipeline absorbs without discarding. All workers share
 * one {@link RateLimiter}; every worker acquires one permit per generated event ({@link
 * TraceGenerator}'s pacing hook), so the configured rate bounds the total production regardless of
 * the thread count.
 *
 * <p>A governor thread samples the appender and sender counters every {@code
 * --adjust-interval-seconds}: a window with discarded events, a pending queue above half the
 * threshold, a full in-flight write backlog at the sender, or new asynchronous write failures means
 * the pipeline is saturated, so the rate halves (floored at {@code --min-rate-eps}); a clean window
 * means there is headroom, so the rate probes upward by multiplying it by 1.25. The peak sustained
 * dispatch rate observed in a discard-free window is reported as the measured end-to-end
 * throughput.
 *
 * <p>The run stops itself once the ceiling is found: {@link ThroughputGovernor} declares it when
 * probing reproduces the same saturation peak, or when even the minimum rate saturates. The
 * governor then requests a graceful stop, workers finish their current traces, and the summary is
 * printed - {@code --duration-hours} remains only as a safety bound for stacks that never saturate.
 *
 * <p>Everything else is identical to a generation run: events flow through the real slf4j &rarr;
 * log4j2 &rarr; DLogAppender &rarr; Netty sender pipeline, reference data is recorded per trace,
 * and the run never fails because of discarded events - counters are informational.
 */
public class ThroughputRunner {
  private static final long DRAIN_TIMEOUT_MILLIS = 60_000;
  private static final long DRAIN_POLL_MILLIS = 50;
  private static final long WORKER_SEED_STRIDE = 1_000_003L;
  private static final long GRACE_PERIOD_MILLIS = 30_000;

  private final ThroughputConfig config;

  /**
   * Governor state, written by the governor thread and read by the summary printer; null until the
   * appender pipeline is initialized.
   */
  private volatile ThroughputGovernor governor;

  public ThroughputRunner(ThroughputConfig config) {
    this.config = config;
  }

  /** Runs the throughput measurement. Returns the process exit code: 0 success, 1 failure. */
  public int run() {
    DLogAppender appender = GenerationRunner.initializeLoggingPipeline();
    if (appender == null) {
      return 1;
    }
    governor =
        new ThroughputGovernor(
            config.getStartRateEps(),
            config.getMinRateEps(),
            appender.tooManyPendingMessagesThreshold / 2);

    long seed = config.resolveSeed();
    String runId = newRunId();
    long startedAtMillis = System.currentTimeMillis();
    GenerationControl control =
        new GenerationControl(resolveDeadlineMillis(startedAtMillis), config.getTraces());

    ReferenceFileWriter writer;
    try {
      writer = new ReferenceFileWriter(config.getOutput());
    } catch (IOException e) {
      System.err.println(
          "Cannot open reference file '" + config.getOutput() + "': " + e.getMessage());
      return 1;
    }

    DLogConnection connection =
        new DLogConnection(
            config.getHost(), config.getPort(), config.getUser(), config.getPassword());
    RateLimiter rateLimiter = RateLimiter.create(config.getStartRateEps());
    ExecutorService executor = Executors.newFixedThreadPool(config.getThreads());
    Thread governorThread =
        new Thread(
            () -> governLoop(appender, connection, control, rateLimiter),
            "dlog-throughput-governor");
    governorThread.setDaemon(true);
    Thread shutdownHook =
        new Thread(
            () -> {
              control.requestStop();
              governorThread.interrupt();
              try {
                executor.awaitTermination(GRACE_PERIOD_MILLIS, TimeUnit.MILLISECONDS);
              } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
              }
            });
    Runtime.getRuntime().addShutdownHook(shutdownHook);
    try {
      writer.writeRunHeader(buildRunHeader(runId, seed, startedAtMillis));
      GenerationRunner.configureAndEnableAppender(appender, connection, runId);
      connection.connectAsync();
      if (!connection.awaitReady(config.getConnectTimeoutSeconds() * 1000L)) {
        control.markFailed(
            "Could not authenticate against "
                + config.getHost()
                + ":"
                + config.getPort()
                + " within "
                + config.getConnectTimeoutSeconds()
                + "s");
        return finish(
            control,
            executor,
            governorThread,
            writer,
            appender,
            connection,
            runId,
            startedAtMillis);
      }
      for (int workerIndex = 0; workerIndex < config.getThreads(); workerIndex++) {
        TraceGenerator generator =
            new TraceGenerator(
                toGeneratorConfig(),
                new Random(seed + WORKER_SEED_STRIDE * (workerIndex + 1)),
                rateLimiter::acquire);
        executor.submit(new SubmissionWorker(generator, writer, control, "worker-" + workerIndex));
      }
      governorThread.start();
      executor.shutdown();
      while (!executor.awaitTermination(1, TimeUnit.SECONDS)) {
        // workers stop on quota, deadline, stop flag or error
      }
      return finish(
          control, executor, governorThread, writer, appender, connection, runId, startedAtMillis);
    } catch (IOException e) {
      control.markFailed("Cannot write reference file: " + e.getMessage());
      return finish(
          control, executor, governorThread, writer, appender, connection, runId, startedAtMillis);
    } catch (InterruptedException e) {
      control.requestStop();
      Thread.currentThread().interrupt();
      return finish(
          control, executor, governorThread, writer, appender, connection, runId, startedAtMillis);
    } finally {
      Runtime.getRuntime().removeShutdownHook(shutdownHook);
    }
  }

  /**
   * Adjusts the shared production rate based on the pipeline's saturation signals.
   *
   * <p>Discards in the sampled window, a pending queue above half the appender threshold, a
   * saturated in-flight write backlog at the sender, or new asynchronous write failures mean the
   * pipeline cannot keep up, so the rate backs off; a clean window with progress means there is
   * headroom, so the rate probes upward. Dispatch throughput of discard-free windows is tracked as
   * the peak sustained rate. When the governor declares a rate ceiling, this loop requests a
   * graceful stop so the run ends by itself and prints its summary.
   */
  private void governLoop(
      DLogAppender appender,
      DLogConnection connection,
      GenerationControl control,
      RateLimiter rateLimiter) {
    long lastAt = System.currentTimeMillis();
    long lastDispatched = appender.getDispatchedEvents();
    long lastDiscarded = appender.getDiscardedEvents();
    long lastWriteFailures = connection.getAsynchronousWriteFailures();

    while (!control.isStopRequested() && !Thread.currentThread().isInterrupted()) {
      try {
        Thread.sleep(config.getAdjustIntervalSeconds() * 1000L);
      } catch (InterruptedException e) {
        return;
      }

      long now = System.currentTimeMillis();
      long dispatched = appender.getDispatchedEvents();
      long discarded = appender.getDiscardedEvents();
      long pending = appender.getLogEventsCountPendingDispatch();
      long writeFailures = connection.getAsynchronousWriteFailures();
      int outstandingWrites = connection.getOutstandingWrites();
      double windowSeconds = Math.max(1, now - lastAt) / 1000.0;
      double dispatchRateEps = (dispatched - lastDispatched) / windowSeconds;
      long windowDiscards = discarded - lastDiscarded;

      governor.onWindow(
          dispatchRateEps,
          windowDiscards,
          pending,
          outstandingWrites,
          writeFailures - lastWriteFailures);
      rateLimiter.setRate(governor.getTargetRateEps());

      System.out.printf(
          "throughput governor: target rate=%.0f eps, window dispatch=%.0f eps,"
              + " window discards=%d, pending=%d, outstanding=%d%n",
          governor.getTargetRateEps(), dispatchRateEps, windowDiscards, pending, outstandingWrites);

      if (governor.isCeilingFound()) {
        System.out.println(
            "throughput governor: rate ceiling found ("
                + governor.getCeilingReason()
                + "),"
                + " stopping the run");
        control.requestStop();
        return;
      }

      lastAt = now;
      lastDispatched = dispatched;
      lastDiscarded = discarded;
      lastWriteFailures = writeFailures;
    }
  }

  /** Stops workers and the governor, drains the pipeline, and prints the run summary. */
  private int finish(
      GenerationControl control,
      ExecutorService executor,
      Thread governorThread,
      ReferenceFileWriter writer,
      DLogAppender appender,
      DLogConnection connection,
      String runId,
      long startedAtMillis) {
    executor.shutdownNow();
    governorThread.interrupt();
    try {
      governorThread.join(2000);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
    drain(appender, connection);
    // Snapshot counters before disable() resets them
    long dispatched = appender.getDispatchedEvents();
    long discarded = appender.getDiscardedEvents();
    long acceptedWrites = connection.getAcceptedWrites();
    long asynchronousWriteFailures = connection.getAsynchronousWriteFailures();
    GenerationRunner.writeSummary(
        writer,
        control,
        runId,
        startedAtMillis,
        dispatched,
        discarded,
        acceptedWrites,
        asynchronousWriteFailures);
    appender.disable();
    connection.close();
    printSummary(
        control,
        runId,
        startedAtMillis,
        dispatched,
        discarded,
        acceptedWrites,
        asynchronousWriteFailures);
    return control.isFailed() ? 1 : 0;
  }

  /**
   * Waits (bounded) until the appender dispatched every event and the connection completed every
   * accepted write, so everything logged via slf4j has been handed to the network before shutdown.
   */
  private void drain(DLogAppender appender, DLogConnection connection) {
    long deadline = System.currentTimeMillis() + DRAIN_TIMEOUT_MILLIS;
    while (System.currentTimeMillis() < deadline
        && (appender.getLogEventsCountPendingDispatch() > 0
            || connection.getOutstandingWrites() > 0)) {
      try {
        Thread.sleep(DRAIN_POLL_MILLIS);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        return;
      }
    }
  }

  /** Adapts the shared parameter keys to the config type consumed by the generation pipeline. */
  private GeneratorConfig toGeneratorConfig() {
    GeneratorConfig ret = new GeneratorConfig();
    ret.setHost(config.getHost());
    ret.setPort(config.getPort());
    ret.setUser(config.getUser());
    ret.setPassword(config.getPassword());
    ret.setThreads(config.getThreads());
    ret.setDurationHours(config.getDurationHours());
    ret.setTraces(config.getTraces());
    ret.setMaxEvents(config.getMaxEvents());
    ret.setMaxMessageBytes(config.getMaxMessageBytes());
    ret.setExceptionRate(config.getExceptionRate());
    ret.setConnectTimeoutSeconds(config.getConnectTimeoutSeconds());
    ret.setOutput(config.getOutput());
    return ret;
  }

  private ReferenceRunHeader buildRunHeader(String runId, long seed, long startedAtMillis) {
    ReferenceRunHeader header = new ReferenceRunHeader();
    header.setRunId(runId);
    header.setStartedAt(Instant.ofEpochMilli(startedAtMillis).toString());
    header.setSeed(seed);
    header.setHost(config.getHost());
    header.setPort(config.getPort());
    header.setThreads(config.getThreads());
    header.setDurationHours(config.getDurationHours());
    header.setTraces(config.getTraces());
    header.setMaxEvents(config.getMaxEvents());
    header.setMaxMessageBytes(config.getMaxMessageBytes());
    header.setExceptionRate(config.getExceptionRate());
    return header;
  }

  private long resolveDeadlineMillis(long startedAtMillis) {
    if (config.getDurationHours() <= 0) {
      return 0;
    }
    return startedAtMillis + (long) (config.getDurationHours() * 3_600_000.0);
  }

  private void printSummary(
      GenerationControl control,
      String runId,
      long startedAtMillis,
      long dispatched,
      long discarded,
      long acceptedWrites,
      long asynchronousWriteFailures) {
    double elapsedSeconds = (System.currentTimeMillis() - startedAtMillis) / 1000.0;
    System.out.println("DLog throughput run finished");
    System.out.println("  run id: " + runId);
    System.out.println("  traces completed: " + control.getCompletedTraces());
    System.out.println("  elapsed seconds: " + elapsedSeconds);
    System.out.println("  dispatched events: " + dispatched);
    System.out.println("  discarded events: " + discarded);
    System.out.println("  accepted writes: " + acceptedWrites);
    System.out.println("  asynchronous write failures: " + asynchronousWriteFailures);
    System.out.printf(
        "  average dispatch rate: %.0f events/sec%n", dispatched / Math.max(elapsedSeconds, 0.001));
    System.out.printf("  final governor rate: %.0f events/sec%n", governor.getTargetRateEps());
    System.out.printf(
        "  peak sustained dispatch rate: %.0f events/sec (discard-free windows)%n",
        governor.getPeakSustainedRateEps());
    System.out.println("  stopped at rate ceiling: " + (governor.isCeilingFound() ? "yes" : "no"));
    System.out.println("  reference file: " + config.getOutput());
    if (control.isFailed()) {
      System.out.println("  run FAILED:");
      for (String error : control.getErrors()) {
        System.out.println("    - " + error);
      }
    }
  }

  private static String newRunId() {
    return String.format("%08x", new SecureRandom().nextInt());
  }
}
