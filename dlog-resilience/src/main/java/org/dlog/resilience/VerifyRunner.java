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
import org.dlog.resilience.VerifyResult.Mismatch;

/**
 * Orchestrates a verification run, which comprises the reference file reading, the Web UI login,
 * the concurrent trace fetching and the comparison summary.
 *
 * <p>Worker threads pull trace indexes from the shared reference list and fetch each trace's
 * messages from DLog Web UI. For every fetched trace the same metrics as during generation are
 * recomputed via {@link TraceMetrics} and compared with the reference record: event count, total
 * messages length and messages hash. Each mismatch category is counted independently, and up to ten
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

  /** Runs verification against the DLog Web UI through the given fetcher of trace events. */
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
    List<TraceReferenceDto> traces = reference.getTraces();

    try {
      fetcher.login();
    } catch (IOException e) {
      // some exceptions (like ConnectException) carry no message - fall back to the class name
      String reason = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
      return reportFailure(
          "Cannot log in to " + config.getBaseUrl() + " as '" + config.getUser() + "': " + reason);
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
        executor.submit(() -> verifyTracesConcurrently(traces, counters, nextTraceIndex));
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

  /**
   * Verifies the traces one by one, each time taking the next index of the shared reference list
   * until the list is exhausted.
   */
  private void verifyTracesConcurrently(
      List<TraceReferenceDto> traces, Counters counters, AtomicInteger nextTraceIndex) {
    while (true) {
      int index = nextTraceIndex.getAndIncrement();
      if (index >= traces.size()) {
        return;
      }
      verifyTrace(traces.get(index), counters);
    }
  }

  private void verifyTrace(TraceReferenceDto referenceTrace, Counters counters) {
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
        counters.addSample(Mismatch.MISSING, referenceTrace.getTraceId());
        break;
      case ERROR:
        counters.processed.incrementAndGet();
        counters.fetchErrors.increment();
        counters.addSample(
            Mismatch.FETCH_ERRORS, referenceTrace.getTraceId() + ": " + result.getErrorMessage());
        break;
      default:
        throw new IllegalStateException("Unknown fetch status: " + result.getStatus());
    }
    reportProgress(counters.processed.get());
  }

  private static void compare(
      TraceReferenceDto referenceTrace, TraceMetrics metrics, Counters counters) {
    String traceId = referenceTrace.getTraceId();
    if (metrics.getEventCount() != referenceTrace.getEventCount()) {
      counters.eventCountMismatches.increment();
      counters.addSample(
          Mismatch.EVENTS_COUNT,
          traceId
              + ": expected "
              + referenceTrace.getEventCount()
              + " events, got "
              + metrics.getEventCount());
    }
    if (metrics.getTotalMessagesLength() != referenceTrace.getTotalMessagesLength()) {
      counters.messagesLengthMismatches.increment();
      counters.addSample(
          Mismatch.MESSAGES_LENGTH,
          traceId
              + ": expected "
              + referenceTrace.getTotalMessagesLength()
              + " bytes, got "
              + metrics.getTotalMessagesLength());
    }
    if (!metrics.messagesHash().equals(referenceTrace.getMessagesHash())) {
      counters.messagesHashMismatches.increment();
      counters.addSample(Mismatch.MESSAGES_HASH, traceId);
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
      for (Map.Entry<Mismatch, List<String>> samples : result.getSamples().entrySet()) {
        System.out.println("    - " + samples.getKey().getLabel() + ":");
        for (String sample : samples.getValue()) {
          System.out.println("        " + sample);
        }
      }
    }
    return result;
  }

  private VerifyResult reportFailure(String message) {
    System.err.println("Verification failed: " + message);
    return new VerifyResult.Builder().failureReason(message).build();
  }

  private static final class Counters {
    final LongAdder checked = new LongAdder();
    final LongAdder missing = new LongAdder();
    final LongAdder eventCountMismatches = new LongAdder();
    final LongAdder messagesLengthMismatches = new LongAdder();
    final LongAdder messagesHashMismatches = new LongAdder();
    final LongAdder fetchErrors = new LongAdder();
    final AtomicLong processed = new AtomicLong();
    // The map keeps the order in which the categories first occur, the order the samples are shown
    // in
    final Map<Mismatch, List<String>> samples = new LinkedHashMap<>();

    synchronized void addSample(Mismatch category, String traceId) {
      List<String> categorySamples = samples.computeIfAbsent(category, key -> new ArrayList<>());
      if (categorySamples.size() < MAX_SAMPLES_PER_CATEGORY) {
        categorySamples.add(traceId);
      }
    }

    VerifyResult toResult(long totalTraces, long malformedLines) {
      Map<Mismatch, List<String>> samplesCopy = new LinkedHashMap<>();
      samples.forEach((key, value) -> samplesCopy.put(key, List.copyOf(value)));
      return new VerifyResult.Builder()
          .totalTraces(totalTraces)
          .tracesChecked(checked.sum())
          .missingTraces(missing.sum())
          .eventCountMismatches(eventCountMismatches.sum())
          .messagesLengthMismatches(messagesLengthMismatches.sum())
          .messagesHashMismatches(messagesHashMismatches.sum())
          .fetchErrors(fetchErrors.sum())
          .malformedReferenceLines(malformedLines)
          .samples(samplesCopy)
          .build();
    }
  }
}
