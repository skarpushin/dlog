package org.dlog.client.appender.api;

import org.dlog.shared.dto.LogEventData;

public interface LogEventSender {

  void send(LogEventData logEventData);
}
