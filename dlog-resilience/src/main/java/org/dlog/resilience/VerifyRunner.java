package org.dlog.resilience;

import java.io.IOException;
import java.nio.file.NoSuchFileException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;

/**
 * Orchestrates a verification run: reference file reading, Web UI login, concurrent trace fetching
 * and the comparison summary.
 *
 * <p>Worker threads pull trace indexes from the shared reference list and fetch each trace's
 * messages from DLog Web UI. For every fetched trace the same metrics as during generation are
 * recomputed via {@link TraceMetrics} and compared with the reference record: event count, total
 * messages length and messages hash. Each mismatch category is counted independently, up to ten
 * sample trace ids are kept per category for the summary. Progress is written to stderr while the
 * run is in progress; the final summary goes to stdout. The exit decision is derived by the caller
 * from the returned {@link VerifyResult}: missing traces, mismatches and fetch errors mean the
 * delivery pipeline lost or corrupted data.
 */
public class VerifyRunner {
  private static final int MAX_SAMPLES_PER_CATEGORY = 10;
  private static final long PROGRESS_INTERVAL = 100;

  private final VerifyConfig config;
  private final TraceLogFetcher fetcher;

  /** Runs verification against the DLog Web UI described by {@code config}. */
  public VerifyRunner(VerifyConfig config) {
    this(config, new DLogWebUiClient(config));
  }

  /** Runs verification against the given fetcher; visible for testing. */
  VerifyRunner(VerifyConfig config, TraceLogFetcher fetcher) {
    this.config = config;
    this.fetcher = fetcher;
  }

  /** Runs verification to completion. */
  public VerifyResult run() {
    ReferenceFileReader reference;
    try {
      reference = ReferenceFileReader.read(config.getInput());
    } catch (IOException e) {
      return reportFailure(
          "Cannot read reference file '"
              + config.getInput()
              + "': "
              + (e instanceof NoSuchFileException ? "file does not exist" : e.getMessage()));
    }
    List<TraceReference> traces = reference.getTraces();

    try {
      fetcher.login();
    } catch (IOException e) {
      // some exceptions (like ConnectException) carry no message - fall back to the class name
      String reason = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
      return reportFailure(
          "Cannot log in to "
              + config.getBaseUrl()
              + " as '"
              + config.getUser()
              + "': "
              + reason);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return reportFailure("Interrupted while logging in to " + config.getBaseUrl());
    }

    long startedAtMillis = System.currentTimeMillis();
    Counters counters = new Counters();
    AtomicInteger nextTraceIndex = new AtomicInteger();
    ExecutorService executor = Executors.newFixedThreadPool(config.getThreads());
    try {
      for (int worker = 0; worker < config.getThreads(); worker++) {
        executor.submit(
            () -> {
              while (true) {
                int index = nextTraceIndex.getAndIncrement();
                if (index >= traces.size()) {
                  return;
                }
                verifyTrace(traces.get(index), counters);
              }
            });
      }
    } finally {
      executor.shutdown();
      try {
        while (!executor.awaitTermination(1, TimeUnit.SECONDS)) {
          // workers finish trace by trace
        }
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        executor.shutdownNow();
        return reportFailure("Interrupted while waiting for verification workers");
      }
    }

    return printSummary(reference, counters, startedAtMillis);
  }

  private void verifyTrace(TraceReference referenceTrace, Counters counters) {
    TraceMetrics metrics = new TraceMetrics();
    TraceFetchResult result =
        fetcher.fetchTraceEvents(referenceTrace.getTraceId(), metrics::update);
    switch (result.getStatus()) {
      case FOUND:
        counters.processed.incrementAndGet();
        counters.checked.increment();
        compare(referenceTrace, metrics, counters);
        break;
      case NOT_FOUND:
        counters.processed.incrementAndGet();
        counters.missing.increment();
        counters.addSample(VerifyResult.SAMPLE_MISSING, referenceTrace.getTraceId());
        break;
      case ERROR:
        counters.processed.incrementAndGet();
        counters.fetchErrors.increment();
        counters.addSample(
            VerifyResult.SAMPLE_FETCH_ERRORS,
            referenceTrace.getTraceId() + ": " + result.getErrorMessage());
        break;
      default:
        throw new IllegalStateException("Unknown fetch status: " + result.getStatus());
    }
    reportProgress(counters.processed.get());
  }

  private static void compare(
      TraceReference referenceTrace, TraceMetrics metrics, Counters counters) {
    String traceId = referenceTrace.getTraceId();
    if (metrics.getEventCount() != referenceTrace.getEventCount()) {
      counters.eventCountMismatches.increment();
      counters.addSample(
          VerifyResult.SAMPLE_EVENTS_COUNT,
          traceId
              + ": expected "
              + referenceTrace.getEventCount()
              + " events, got "
              + metrics.getEventCount());
    }
    if (metrics.getTotalMessagesLength() != referenceTrace.getTotalMessagesLength()) {
      counters.messagesLengthMismatches.increment();
      counters.addSample(
          VerifyResult.SAMPLE_MESSAGES_LENGTH,
          traceId
              + ": expected "
              + referenceTrace.getTotalMessagesLength()
              + " bytes, got "
              + metrics.getTotalMessagesLength());
    }
    if (!metrics.messagesHash().equals(referenceTrace.getMessagesHash())) {
      counters.messagesHashMismatches.increment();
      counters.addSample(VerifyResult.SAMPLE_MESSAGES_HASH, traceId);
    }
  }

  private void reportProgress(long processed) {
    if (processed % PROGRESS_INTERVAL == 0) {
      System.err.println("verified " + processed + " traces");
    }
  }

  private VerifyResult printSummary(
      ReferenceFileReader reference, Counters counters, long startedAtMillis) {
    if (reference.getMalformedLines() > 0) {
      System.err.println(
          "WARNING: skipped " + reference.getMalformedLines() + " malformed reference file lines");
    }
    VerifyResult result =
        counters.toResult(reference.getTraces().size(), reference.getMalformedLines());
    System.out.println("DLog resilience verification finished");
    System.out.println("  web ui: " + config.getBaseUrl());
    System.out.println("  reference file: " + config.getInput());
    System.out.println("  traces in reference: " + result.getTotalTraces());
    System.out.println("  traces checked: " + result.getTracesChecked());
    System.out.println(
        "  missing traces: "
            + result.getMissingTraces()
            + " ("
            + result.missingPercentage()
            + "% of total)");
    System.out.println(
        "  traces with mismatched events count: " + result.getEventCountMismatches());
    System.out.println(
        "  traces with mismatched messages length: " + result.getMessagesLengthMismatches());
    System.out.println(
        "  traces with mismatched messages hash: " + result.getMessagesHashMismatches());
    System.out.println("  fetch errors: " + result.getFetchErrors());
    System.out.println(
        "  elapsed seconds: " + (System.currentTimeMillis() - startedAtMillis) / 1000.0);

    if (!result.isSuccess()) {
      System.out.println("  verification FAILED:");
      for (Map.Entry<String, List<String>> samples : result.getSamples().entrySet()) {
        System.out.println("    - " + samples.getKey() + ":");
        for (String sample : samples.getValue()) {
          System.out.println("        " + sample);
        }
      }
    }
    return result;
  }

  private VerifyResult reportFailure(String message) {
    System.err.println("Verification failed: " + message);
    return VerifyResult.failed(0, message);
  }

  private static final class Counters {
    final LongAdder checked = new LongAdder();
    final LongAdder missing = new LongAdder();
    final LongAdder eventCountMismatches = new LongAdder();
    final LongAdder messagesLengthMismatches = new LongAdder();
    final LongAdder messagesHashMismatches = new LongAdder();
    final LongAdder fetchErrors = new LongAdder();
    final AtomicLong processed = new AtomicLong();
    final Map<String, List<String>> samples = new LinkedHashMap<>();

    synchronized void addSample(String category, String traceId) {
      List<String> categorySamples = samples.computeIfAbsent(category, key -> new ArrayList<>());
      if (categorySamples.size() < MAX_SAMPLES_PER_CATEGORY) {
        categorySamples.add(traceId);
      }
    }

    VerifyResult toResult(long totalTraces, long malformedLines) {
      Map<String, List<String>> samplesCopy = new LinkedHashMap<>();
      samples.forEach((key, value) -> samplesCopy.put(key, List.copyOf(value)));
      return new VerifyResult(
          totalTraces,
          checked.sum(),
          missing.sum(),
          eventCountMismatches.sum(),
          messagesLengthMismatches.sum(),
          messagesHashMismatches.sum(),
          fetchErrors.sum(),
          malformedLines,
          samplesCopy,
          null);
    }
  }
}
