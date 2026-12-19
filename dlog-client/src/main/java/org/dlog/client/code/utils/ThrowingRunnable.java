package org.dlog.client.code.utils;

@FunctionalInterface
public interface ThrowingRunnable {
  void run() throws Exception;
}
