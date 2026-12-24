package org.dlog.shared.io;

import com.google.gson.Gson;
import java.nio.charset.StandardCharsets;
import org.dlog.shared.dto.LogEventData;

public class LogEventDataIoGsonImpl implements LogEventDataIo {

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

  /**
   * @throws IllegalArgumentException when the payload is not a valid JSON representation of {@link
   *     LogEventData}; its message quotes the whole payload, which is what is needed to find out
   *     why
   */
  @Override
  public LogEventData deserialize(byte[] data) {
    String payloadStr = new String(data, StandardCharsets.UTF_8);
    try {
      return gson.fromJson(payloadStr, LogEventData.class);
    } catch (Exception e) {
      throw new IllegalArgumentException(
          "JSON cannot be deserialized: \n\n" + payloadStr + "\n\n", e);
    }
  }
}
