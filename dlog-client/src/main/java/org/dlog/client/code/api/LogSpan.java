package org.dlog.client.code.api;

import java.io.Closeable;
import org.dlog.client.code.dto.DLogContext;

public interface LogSpan extends Closeable, DLogInsightsLogger {

  void close();

  String getTraceId();

  String getParentSpanId();

  String getSpanId();

  DLogContext getContext();
}
