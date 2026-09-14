package org.dlog.client.code.api;

import org.dlog.client.code.dto.DLogContext;
import org.dlog.client.code.dto.DLogInputParameters;

public interface DLogContextFactory {

  DLogContext createRoot();

  DLogContext createNested(DLogInputParameters dLogInputParameters);

  DLogContext createNested(DLogContext parent);

  TraceIdGenerator getTraceIdGenerator();
}
