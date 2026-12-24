package org.dlog.client.code;

import java.util.function.BiConsumer;
import org.dlog.client.code.utils.ThrowingRunnable;

/**
 * Runs pieces of work in a DLog span without the caller opening and closing one. A runner is bound
 * to the span that was current when it was obtained. Whether the work then runs in that same span
 * ({@link DLogContextHolder#sameSpanRunner()}) or in a new child of it ({@link
 * DLogContextHolder#nestedSpanRunner()}) is decided by which of the two was called. With no span
 * current a fresh root span is used either way.
 */
public interface LogSpanRunner {
  /** Runs the work; an exception is logged in the span at WARN and rethrown. */
  void run(String action, Runnable work);

  /** As {@link #run(String, Runnable)}, for work that may throw a checked exception. */
  void runChecked(String action, ThrowingRunnable work) throws Exception;

  /**
   * Runs the work, which may throw a checked exception; an exception is logged in the span at ERROR
   * and is not rethrown.
   */
  void runNoThrow(String action, ThrowingRunnable work);

  /**
   * Wraps the work into a {@link Runnable} that another thread can run; it executes as {@link
   * #run(String, Runnable)}.
   */
  Runnable wrap(String action, Runnable work);

  /**
   * Wraps work that may throw a checked exception into a {@link Runnable} that another thread can
   * run; it executes as {@link #runNoThrow(String, ThrowingRunnable)}.
   */
  Runnable wrapNoThrow(String action, ThrowingRunnable work);

  /**
   * Returns a continuation for {@code whenComplete} or {@code handle} that runs as {@link
   * #run(String, Runnable)}.
   */
  <T> BiConsumer<T, Throwable> runOnCompletion(
      String action, BiConsumer<T, Throwable> continuation);

  /**
   * Returns a continuation for {@code whenComplete} or {@code handle} that runs as {@link
   * #runNoThrow(String, ThrowingRunnable)}.
   */
  <T> BiConsumer<T, Throwable> runNoThrowOnCompletion(
      String action, BiConsumer<T, Throwable> continuation);
}
