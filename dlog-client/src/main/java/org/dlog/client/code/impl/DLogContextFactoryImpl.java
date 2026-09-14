package org.dlog.client.code.impl;

import com.google.common.base.Preconditions;
import org.dlog.client.code.api.DLogContextFactory;
import org.dlog.client.code.api.TraceIdGenerator;
import org.dlog.client.code.dto.DLogContext;
import org.dlog.client.code.dto.DLogInputParameters;

public class DLogContextFactoryImpl implements DLogContextFactory {
  private final TraceIdGenerator traceIdGenerator;

  public DLogContextFactoryImpl(TraceIdGenerator traceIdGenerator) {
    Preconditions.checkNotNull(traceIdGenerator, "traceIdGenerator required");
    this.traceIdGenerator = traceIdGenerator;
  }

  @Override
  public DLogContext createRoot() {
    DLogContext ret = new DLogContext();
    ret.setTraceId(traceIdGenerator.generate());
    ret.setParentSpanId(null); // just being explicit about this
    ret.setSpanId(ret.getTraceId());
    return ret;
  }

  @Override
  public DLogContext createNested(DLogInputParameters parent) {
    Preconditions.checkNotNull(parent, "parent required");
    DLogContext ret = new DLogContext();
    ret.setTraceId(parent.getTraceId());
    ret.setParentSpanId(parent.getParentSpanId());
    ret.setSpanId(traceIdGenerator.generate());
    return ret;
  }

  @Override
  public DLogContext createNested(DLogContext parent) {
    Preconditions.checkNotNull(parent, "parent required");
    DLogContext ret = new DLogContext();
    ret.setTraceId(parent.getTraceId());
    ret.setParentSpanId(parent.getSpanId());
    ret.setSpanId(traceIdGenerator.generate());
    return ret;
  }

  @Override
  public TraceIdGenerator getTraceIdGenerator() {
    return traceIdGenerator;
  }
}
