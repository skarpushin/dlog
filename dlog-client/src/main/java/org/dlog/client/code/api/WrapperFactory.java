package org.dlog.client.code.api;

import java.util.concurrent.Callable;

public interface WrapperFactory {
  Runnable wrap(Runnable runnable);

  <V> Callable<V> wrap(Callable<V> callable);
}
