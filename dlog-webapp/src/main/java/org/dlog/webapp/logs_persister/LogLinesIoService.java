package org.dlog.webapp.logs_persister;

import java.util.function.Function;
import org.dlog.shared.dto.LogEventData;

public interface LogLinesIoService {

  void persistLogEvent(LogEventData dto);

  /** Delete file for traceId */
  void delete(String traceId);

  /** Call this method to pump log contents to consumer */
  void pump(String traceId, Function<LogEventData, Boolean> consumer);

  void deleteAll();
}
