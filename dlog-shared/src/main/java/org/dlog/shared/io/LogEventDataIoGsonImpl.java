package org.dlog.shared.io;

import com.google.gson.Gson;
import java.nio.charset.StandardCharsets;
import org.dlog.shared.dto.LogEventData;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class LogEventDataIoGsonImpl implements LogEventDataIo {
  private final Logger log = LoggerFactory.getLogger(getClass());

  private final Gson gson;

  public LogEventDataIoGsonImpl() {
    this(new Gson());
  }

  public LogEventDataIoGsonImpl(Gson gson) {
    if (gson == null) {
      throw new IllegalArgumentException("gson required");
    }

    this.gson = gson;
  }

  @Override
  public byte[] serialize(LogEventData data) {
    return gson.toJson(data).getBytes(StandardCharsets.UTF_8);
  }

  @Override
  public LogEventData deserialize(byte[] data) {
    String payloadStr = new String(data, StandardCharsets.UTF_8);
    try {
      return gson.fromJson(payloadStr, LogEventData.class);
    } catch (Exception jse) {
      log.error("JSON cannot be deserialized: \n\n{}\n\n", payloadStr);
      throw jse;
    }
  }
}
