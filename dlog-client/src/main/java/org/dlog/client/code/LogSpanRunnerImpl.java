package org.dlog.client.code;

import com.google.common.base.Preconditions;
import java.util.function.BiConsumer;
import java.util.function.Function;
import org.dlog.client.code.api.LogSpan;
import org.dlog.client.code.dto.DLogContext;
import org.dlog.client.code.utils.ThrowingRunnable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.event.Level;

public class LogSpanRunnerImpl implements LogSpanRunner {
  private static final Logger log = LoggerFactory.getLogger(LogSpanRunnerImpl.class);

  /** Context that was active when this runner was created; {@code null} when no span was open. */
  private final DLogContext context;

  /**
   * Opens the span for the work in that context. It is either the very same span again (see {@link
   * DLogContextHolder#spanFromContext(DLogContext)}) or a new child of it (see {@link
   * DLogContextHolder#nestedSpan(DLogContext)}).
   */
  private final Function<DLogContext, LogSpan> openSpan;

  /**
   * Logger that an exception is reported under; {@link LogSpanRunner#withLogger(Logger)} replaces
   * it.
   */
  private Logger logger = log;

  /** Level that an exception is reported at when the runner rethrows it. */
  private Level rethrowLevel = Level.WARN;

  /** Level that an exception is reported at when the runner does not rethrow it. */
  private Level noThrowLevel = Level.ERROR;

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
      } catch (Throwable exception) {
        // Logged here so that it carries the span; the caller deals with the exception
        logException(rethrowLevel, action, exception);
        throw exception;
      }
    }
  }

  @Override
  public void runChecked(String action, ThrowingRunnable work) throws Exception {
    try (LogSpan ignored = open(action)) {
      try {
        work.run();
      } catch (Throwable exception) {
        // Logged here so that it carries the span; the caller deals with the exception
        logException(rethrowLevel, action, exception);
        throw exception;
      }
    }
  }

  @Override
  public void runNoThrow(String action, ThrowingRunnable work) {
    try (LogSpan ignored = open(action)) {
      try {
        work.run();
      } catch (Throwable exception) {
        logException(noThrowLevel, action, exception);
      }
    }
  }

  private void logException(Level level, String action, Throwable exception) {
    // setCause: with Log4j2 as the SLF4J provider the fluent call drops a throwable passed as an
    // argument, and the record would carry no exception
    logger.atLevel(level).setCause(exception).log("Action '{}' failed", action);
  }

  @Override
  public LogSpanRunner withLogLevel(Level level) {
    Preconditions.checkNotNull(level, "level required");
    rethrowLevel = level;
    noThrowLevel = level;
    return this;
  }

  @Override
  public LogSpanRunner withLogger(Class<?> clazz) {
    Preconditions.checkNotNull(clazz, "clazz required");
    return withLogger(LoggerFactory.getLogger(clazz));
  }

  @Override
  public LogSpanRunner withLogger(Logger logger) {
    Preconditions.checkNotNull(logger, "logger required");
    this.logger = logger;
    return this;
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
    return (result, exception) -> run(action, () -> continuation.accept(result, exception));
  }

  @Override
  public <T> BiConsumer<T, Throwable> runNoThrowOnCompletion(
      String action, BiConsumer<T, Throwable> continuation) {
    return (result, exception) -> runNoThrow(action, () -> continuation.accept(result, exception));
  }
}
