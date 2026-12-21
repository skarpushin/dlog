package org.dlog.client.code;

import java.util.function.BiConsumer;
import java.util.function.Function;
import org.dlog.client.code.api.LogSpan;
import org.dlog.client.code.dto.DLogContext;
import org.dlog.client.code.utils.ThrowingRunnable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class LogSpanRunnerImpl implements LogSpanRunner {
  private static final Logger log = LoggerFactory.getLogger(LogSpanRunnerImpl.class);

  /** Context that was active when this impl was created. Might be null! */
  private final DLogContext context;

  /**
   * Opens the span for the work in that context: either the very same span again (see {@link
   * DLogContextHolder#spanFromContext(DLogContext)}) or a new child of it (see {@link
   * DLogContextHolder#nestedSpan(DLogContext)}).
   */
  private final Function<DLogContext, LogSpan> openSpan;

  public LogSpanRunnerImpl(DLogContext context, Function<DLogContext, LogSpan> openSpan) {
    this.context = context;
    this.openSpan = openSpan;
  }

  /**
   * Opens the span the work runs in and makes it current on the calling thread. The caller closes
   * it. With no context a root span is opened.
   */
  protected LogSpan open(String action) {
    LogSpan ret = context == null ? DLogContextHolder.rootSpan() : openSpan.apply(context);
    ret.setAction(action);
    return ret;
  }

  @Override
  public void run(String action, Runnable work) {
    try (LogSpan ignored = open(action)) {
      try {
        work.run();
      } catch (Throwable failure) {
        // Logged here so that it carries the span; the caller deals with the failure
        log.warn("Action '{}' failed", action, failure);
        throw failure;
      }
    }
  }

  @Override
  public void runChecked(String action, ThrowingRunnable work) throws Exception {
    try (LogSpan ignored = open(action)) {
      try {
        work.run();
      } catch (Throwable failure) {
        // Logged here so that it carries the span; the caller deals with the failure
        log.warn("Action '{}' failed", action, failure);
        throw failure;
      }
    }
  }

  @Override
  public void runNoThrow(String action, ThrowingRunnable work) {
    try (LogSpan ignored = open(action)) {
      try {
        work.run();
      } catch (Throwable failure) {
        log.error("Action '{}' failed", action, failure);
      }
    }
  }

  @Override
  public Runnable wrap(String action, Runnable work) {
    return () -> run(action, work);
  }

  @Override
  public Runnable wrapNoThrow(String action, ThrowingRunnable work) {
    return () -> runNoThrow(action, work);
  }

  @Override
  public <T> BiConsumer<T, Throwable> runOnCompletion(
      String action, BiConsumer<T, Throwable> continuation) {
    return (result, failure) -> run(action, () -> continuation.accept(result, failure));
  }

  @Override
  public <T> BiConsumer<T, Throwable> runNoThrowOnCompletion(
      String action, BiConsumer<T, Throwable> continuation) {
    return (result, failure) -> runNoThrow(action, () -> continuation.accept(result, failure));
  }
}
