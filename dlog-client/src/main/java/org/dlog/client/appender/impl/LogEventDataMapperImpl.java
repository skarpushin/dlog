package org.dlog.client.appender.impl;

import com.google.common.base.Preconditions;
import org.dlog.client.appender.api.LogEventDataAdapter;
import org.dlog.client.appender.api.LogEventDataMapper;
import org.dlog.client.appender.api.MicroserviceExecutionInfo;
import org.dlog.shared.dto.LogEventData;

public class LogEventDataMapperImpl implements LogEventDataMapper {
  private final MicroserviceExecutionInfo microserviceExecutionInfo;

  public LogEventDataMapperImpl(MicroserviceExecutionInfo microserviceExecutionInfo) {
    Preconditions.checkNotNull(microserviceExecutionInfo, "microserviceExecutionInfo required");
    this.microserviceExecutionInfo = microserviceExecutionInfo;
  }

  @Override
  public LogEventData map(LogEventDataAdapter logEventDataAdapter) {
    LogEventData data = new LogEventData();
    data.setTimeStamp(logEventDataAdapter.getTimeStamp());
    data.setSeverity(logEventDataAdapter.getSeverity());
    data.setTraceId(logEventDataAdapter.getTraceId());
    data.setSpanId(logEventDataAdapter.getSpanId());
    data.setParentSpanId(logEventDataAdapter.getParentSpanId());
    data.setThread(logEventDataAdapter.getThread());
    data.setLoggerName(logEventDataAdapter.getLoggerName());
    data.setAction(logEventDataAdapter.getAction());
    data.setUser(logEventDataAdapter.getUser());
    data.setIp(logEventDataAdapter.getIp());
    data.setTenantId(logEventDataAdapter.getTenantId());
    data.setMessage(logEventDataAdapter.getMessage());
    data.setExceptionsChain(logEventDataAdapter.getExceptionsChain());
    data.setServiceName(microserviceExecutionInfo.getServiceName());
    data.setServiceVersion(microserviceExecutionInfo.getServiceVersion());
    data.setNodeIp(microserviceExecutionInfo.getNodeIp());
    data.setNodeName(microserviceExecutionInfo.getNodeName());
    return data;
  }
}
