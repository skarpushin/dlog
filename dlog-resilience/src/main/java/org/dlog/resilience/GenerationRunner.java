package org.dlog.resilience;

import java.io.IOException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.dlog.client.appender.impl.LogEventDataMapperImpl;
import org.dlog.client.appender.impl.MicroserviceExecutionInfoStaticImpl;
import org.dlog.client.appender.log4j2.DLogAppender;
import org.dlog.client.appender.log4j2.LogEventDataAdapterFactoryLog4j2Impl;
import org.dlog.shared.netty.ExceptionUtils;
import org.slf4j.LoggerFactory;

/**
 * Orchestrates a complete generation run, which comprises the worker threads, the logging pipeline,
 * the reference file and the summary.
 *
 * <p>Logs are submitted end to end exactly like a real application does. Workers call slf4j loggers
 * inside root spans, and events flow through log4j2 into {@link DLogAppender}, which dispatches
 * them over a single {@link DLogConnection} to the DLog server with its own retry and reconnection
 * behavior. By default, generation paces the event stream: every event is preceded by a uniformly
 * random pause of 0 to {@code --event-delay-millis} milliseconds (default 4 ms), so events arrive
 * at a realistic pace instead of a flood. With {@code --event-delay-millis 0} generation runs at
 * full speed without pacing, so the appender's bounded queue, its discard threshold and the
 * sender's retries are exercised exactly as in production. The reference file records exactly what
 * was sent to slf4j, and the test checks that all of it reached the server.
 *
 * <p>Each worker thread gets its own seeded generator, so runs with the same {@code --seed}
 * reproduce the same generated data. A JVM shutdown hook requests a graceful stop: workers finish
 * the trace they are generating and exit; completed traces remain in the reference file. Events
 * already buffered by the appender are drained before the connection is closed as a best-effort
 * shutdown flush.
 *
 * <p>The generator is a pure producer that sends data and records reference data, exactly like a
 * real application. It performs no validation or verification of the communication between the
 * client and the server, and the run never fails because of discarded events or undelivered writes.
 * The exit code reflects only local failures, which are authentication that did not succeed within
 * the startup budget, reference-file I/O errors, and generation errors. Dispatch and delivery
 * counters are recorded in the summary as informational diagnostics only.
 */
public class GenerationRunner {
  private static final long GRACE_PERIOD_MILLIS = 30_000;
  private static final long DRAIN_TIMEOUT_MILLIS = 60_000;
  private static final long DRAIN_POLL_MILLIS = 50;
  private static final long WORKER_SEED_STRIDE = 1_000_003L;
  private static final String SERVICE_NAME = "dlog-resilience";
  private static final String SERVICE_VERSION = "1";

  private final GeneratorConfig config;

  public GenerationRunner(GeneratorConfig config) {
    this.config = config;
  }

  /**
   * Runs generation to completion. Returns the process exit code, which is 0 on success and 1 on
   * failure.
   */
  public int run() {
    DLogAppender appender = initializeLoggingPipeline();
    if (appender == null) {
      return 1;
    }

    long seed = config.resolveSeed();
    String runId = newRunId();
    long startedAtMillis = System.currentTimeMillis();
    GenerationControl control =
        new GenerationControl(resolveDeadlineMillis(startedAtMillis), config.getTraces());

    ReferenceFileWriter writer;
    try {
      writer = new ReferenceFileWriter(config.getOutput());
    } catch (IOException e) {
      ErrorReports.print("Cannot open reference file '" + config.getOutput() + "'", e);
      return 1;
    }

    DLogConnection connection = createConnection();
    ExecutorService executor = Executors.newFixedThreadPool(config.getThreads());
    Thread shutdownHook = new Thread(() -> requestGracefulStop(control, executor));
    Runtime.getRuntime().addShutdownHook(shutdownHook);
    try {
      writer.writeRunHeader(buildRunHeader(runId, seed, startedAtMillis));
      configureAndEnableAppender(appender, connection, runId);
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
        return finish(control, executor, writer, appender, connection, runId, startedAtMillis);
      }
      for (int workerIndex = 0; workerIndex < config.getThreads(); workerIndex++) {
        TraceGenerator generator =
            new TraceGenerator(
                config,
                new Random(seed + WORKER_SEED_STRIDE * (workerIndex + 1)),
                newEventPacer(control));
        executor.submit(new SubmissionWorker(generator, writer, control, "worker-" + workerIndex));
      }
      executor.shutdown();
      while (!executor.awaitTermination(1, TimeUnit.SECONDS)) {
        // workers stop on quota, deadline, stop flag or error
      }
      return finish(control, executor, writer, appender, connection, runId, startedAtMillis);
    } catch (IOException e) {
      control.markFailed("Cannot write reference file: " + ExceptionUtils.getAllMessagesRaw(e));
      return finish(control, executor, writer, appender, connection, runId, startedAtMillis);
    } catch (InterruptedException e) {
      control.requestStop();
      Thread.currentThread().interrupt();
      return finish(control, executor, writer, appender, connection, runId, startedAtMillis);
    } finally {
      Runtime.getRuntime().removeShutdownHook(shutdownHook);
    }
  }

  /**
   * Forces log4j2 initialization so the plugin configuration creates {@link DLogAppender#INSTANCE}
   * and returns it, or {@code null} (after printing a clear error) when the appender is missing.
   *
   * <p>Package-visible so {@link ThroughputRunner} can set up the same pipeline.
   */
  static DLogAppender initializeLoggingPipeline() {
    // Triggering slf4j/log4j2 initialization loads log4j2.xml, instantiates DLogAppender and
    // publishes DLogAppender.INSTANCE
    LoggerFactory.getLogger(GenerationRunner.class);
    DLogAppender appender = DLogAppender.INSTANCE;
    if (appender == null) {
      System.err.println(
          "DLogAppender.INSTANCE is null which means that the log4j2 configuration is not using"
              + " the DLogAppender plugin. The packaged log4j2.xml defines it; if you provide your"
              + " own configuration, add the appender with the packages attribute set to"
              + " org.dlog.client.appender.log4j2");
      return null;
    }
    // Drop anything buffered before the run starts so counters begin from zero
    appender.disable();
    return appender;
  }

  private DLogConnection createConnection() {
    return new DLogConnection(
        config.getHost(), config.getPort(), config.getUser(), config.getPassword());
  }

  /**
   * Builds the per-event pacing hook for generation workers, which applies a uniformly random pause
   * of 0 to {@code --event-delay-millis} milliseconds before each event, or no pause when the delay
   * is 0. The pauses use a dedicated {@link Random} (not the worker's seeded one), so the same
   * {@code --seed} still reproduces the same generated data regardless of pacing. Pauses are
   * skipped once a graceful stop is requested, so the in-flight trace finishes at full speed within
   * the grace period.
   */
  Runnable newEventPacer(GenerationControl control) {
    int maxDelayMillis = config.getEventDelayMillis();
    if (maxDelayMillis <= 0) {
      return () -> {};
    }
    Random delayRandom = new Random();
    return () -> {
      if (control.isStopRequested()) {
        return;
      }
      try {
        Thread.sleep(delayRandom.nextInt(maxDelayMillis + 1));
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
    };
  }

  static void configureAndEnableAppender(
      DLogAppender appender, DLogConnection connection, String runId) {
    appender.setLogEventDataAdapterFactory(new LogEventDataAdapterFactoryLog4j2Impl());
    appender.setLogEventSender(connection);
    appender.setLogEventDataMapper(
        new LogEventDataMapperImpl(
            new MicroserviceExecutionInfoStaticImpl(
                SERVICE_NAME, SERVICE_VERSION, "127.0.0.1", runId)));
    appender.enable();
  }

  private int finish(
      GenerationControl control,
      ExecutorService executor,
      ReferenceFileWriter writer,
      DLogAppender appender,
      DLogConnection connection,
      String runId,
      long startedAtMillis) {
    executor.shutdownNow();
    drain(appender, connection);
    // Snapshot counters before disable() resets them
    long dispatched = appender.getDispatchedEvents();
    long discarded = appender.getDiscardedEvents();
    long acceptedWrites = connection.getAcceptedWrites();
    long asynchronousWriteFailures = connection.getAsynchronousWriteFailures();
    writeSummary(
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
   * Waits, bounded by a timeout, until the appender has dispatched every event and the connection
   * has completed every accepted write, so everything logged via slf4j reaches the network before
   * shutdown.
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

  private ReferenceRunHeaderDto buildRunHeader(String runId, long seed, long startedAtMillis) {
    ReferenceRunHeaderDto header = new ReferenceRunHeaderDto();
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

  /** Gives workers a grace period to finish the current trace when the JVM is shutting down. */
  private static void requestGracefulStop(GenerationControl control, ExecutorService executor) {
    control.requestStop();
    try {
      executor.awaitTermination(GRACE_PERIOD_MILLIS, TimeUnit.MILLISECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  /**
   * Writes the run summary record; this method is package-visible so that {@link ThroughputRunner}
   * writes the same record format.
   */
  static void writeSummary(
      ReferenceFileWriter writer,
      GenerationControl control,
      String runId,
      long startedAtMillis,
      long dispatched,
      long discarded,
      long acceptedWrites,
      long asynchronousWriteFailures) {
    ReferenceRunSummaryDto summary = new ReferenceRunSummaryDto();
    summary.setRunId(runId);
    summary.setTracesCompleted(control.getCompletedTraces());
    summary.setElapsedMillis(System.currentTimeMillis() - startedAtMillis);
    summary.setDispatchedEvents(dispatched);
    summary.setDiscardedEvents(discarded);
    summary.setAcceptedWrites(acceptedWrites);
    summary.setAsynchronousWriteFailures(asynchronousWriteFailures);
    try {
      writer.writeSummary(summary);
    } catch (IOException e) {
      ErrorReports.print("Cannot write the summary record", e);
    }
    try {
      writer.close();
    } catch (IOException e) {
      ErrorReports.print("Cannot close the reference file", e);
    }
  }

  private void printSummary(
      GenerationControl control,
      String runId,
      long startedAtMillis,
      long dispatched,
      long discarded,
      long acceptedWrites,
      long asynchronousWriteFailures) {
    System.out.println("DLog resilience generation finished");
    System.out.println("  run id: " + runId);
    System.out.println("  traces completed: " + control.getCompletedTraces());
    System.out.println(
        "  elapsed seconds: " + (System.currentTimeMillis() - startedAtMillis) / 1000.0);
    System.out.println("  dispatched events: " + dispatched);
    System.out.println("  discarded events: " + discarded);
    System.out.println("  accepted writes: " + acceptedWrites);
    System.out.println("  asynchronous write failures: " + asynchronousWriteFailures);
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
