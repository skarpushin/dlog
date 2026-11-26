package org.dlog.resilience;

import java.io.IOException;

/**
 * Generates traces until the run quota, deadline or graceful stop is reached.
 *
 * <p>One worker owns one {@link TraceGenerator}, producing traces sequentially: log events through
 * the slf4j pipeline (optionally paced by the runner's random per-event pause), record reference
 * metrics, repeat. Reference metrics describe exactly what was sent to slf4j, so the reference file
 * is an inventory of the generated log data; the resilience test then checks that this inventory
 * reached the server. Reference records are written through the shared {@link ReferenceFileWriter},
 * one line per fully generated trace. Queueing, discards, delivery retries and reconnections are
 * the logging pipeline's (appender + sender) own production behavior.
 */
public class SubmissionWorker implements Runnable {

  private final TraceGenerator generator;
  private final ReferenceFileWriter writer;
  private final GenerationControl control;
  private final String workerName;

  public SubmissionWorker(
      TraceGenerator generator,
      ReferenceFileWriter writer,
      GenerationControl control,
      String workerName) {
    this.generator = generator;
    this.writer = writer;
    this.control = control;
    this.workerName = workerName;
  }

  @Override
  public void run() {
    try {
      while (!control.isStopRequested() && control.tryClaimTrace()) {
        TraceReference reference = generator.generateTrace();
        writer.writeTrace(reference);
        control.traceCompleted();
      }
    } catch (IOException e) {
      control.markFailed(workerName + " failed to write reference file: " + e.getMessage());
    } catch (RuntimeException e) {
      control.markFailed(workerName + " generation failed: " + e);
    }
  }
}
