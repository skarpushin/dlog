package org.dlog.shared.io;

import org.dlog.shared.dto.LogEventData;

public interface LogEventDataIo {
  byte[] serialize(LogEventData data);

  LogEventData deserialize(byte[] data);
}
