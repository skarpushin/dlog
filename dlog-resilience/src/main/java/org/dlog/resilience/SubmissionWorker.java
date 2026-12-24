package org.dlog.resilience;

import java.io.IOException;
import org.dlog.shared.netty.ExceptionUtils;

/**
 * Generates traces until the run quota, deadline or graceful stop is reached.
 *
 * <p>One worker owns one {@link TraceGenerator} and produces traces sequentially; each cycle logs
 * the events of one trace through the slf4j pipeline, optionally paced by the runner's random
 * per-event pause, and records the reference metrics. The reference file is an inventory of the
 * generated log data; see {@link ReferenceFileWriter}, through which the worker writes one record
 * per fully generated trace. Queueing, discards, delivery retries and reconnections are the logging
 * pipeline's (appender + sender) own production behavior.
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
        TraceReferenceDto reference = generator.generateTrace();
        writer.writeTrace(reference);
        control.traceCompleted();
      }
    } catch (IOException e) {
      control.markFailed(
          workerName + " failed to write reference file: " + ExceptionUtils.getAllMessagesRaw(e));
    } catch (RuntimeException e) {
      control.markFailed(workerName + " generation failed: " + ExceptionUtils.getAllMessagesRaw(e));
    }
  }
}
