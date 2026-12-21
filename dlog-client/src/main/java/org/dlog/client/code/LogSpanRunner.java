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
  /** Runs the work; a failure is logged in the span at WARN and thrown on. */
  void run(String action, Runnable work);

  /** As {@link #run(String, Runnable)}, for work that may throw a checked exception. */
  void runChecked(String action, ThrowingRunnable work) throws Exception;

  /**
   * Runs the work, which may throw a checked exception; a failure is logged in the span at ERROR
   * and ends there.
   */
  void runNoThrow(String action, ThrowingRunnable work);

  /** The work as a {@link Runnable} to hand to another thread: it runs as {@link #run}. */
  Runnable wrap(String action, Runnable work);

  /**
   * The work, which may throw a checked exception, as a {@link Runnable} to hand to another thread:
   * it runs as {@link #runNoThrow}.
   */
  Runnable wrapNoThrow(String action, ThrowingRunnable work);

  /**
   * The continuation of a future, for {@code whenComplete} or {@code handle}: it runs as {@link
   * #run(String, Runnable)}.
   */
  <T> BiConsumer<T, Throwable> runOnCompletion(
      String action, BiConsumer<T, Throwable> continuation);

  /**
   * The continuation of a future, for {@code whenComplete} or {@code handle}: it runs as {@link
   * #runNoThrow(String, ThrowingRunnable)}.
   */
  <T> BiConsumer<T, Throwable> runNoThrowOnCompletion(
      String action, BiConsumer<T, Throwable> continuation);
}
