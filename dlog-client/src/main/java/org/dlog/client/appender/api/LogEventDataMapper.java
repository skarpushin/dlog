package org.dlog.client.appender.api;

import org.dlog.shared.dto.LogEventData;

public interface LogEventDataMapper {
  LogEventData map(LogEventDataAdapter logEventDataAdapter);
}
