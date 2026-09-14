package org.dlog.shared.io;

import java.io.*;
import org.dlog.shared.dto.LogEventData;

public class LogEventDataIoObjectImpl implements LogEventDataIo {
  @Override
  public byte[] serialize(LogEventData data) {
    try (ByteArrayOutputStream bos = new ByteArrayOutputStream();
        ObjectOutputStream out = new ObjectOutputStream(bos)) {
      out.writeObject(data);
      return bos.toByteArray();
    } catch (IOException e) {
      throw new RuntimeException("serialize failed", e);
    }
  }

  @Override
  public LogEventData deserialize(byte[] data) {
    try (ByteArrayInputStream bis = new ByteArrayInputStream(data);
        ObjectInputStream in = new ObjectInputStream(bis)) {
      return (LogEventData) in.readObject();
    } catch (IOException | ClassNotFoundException e) {
      throw new RuntimeException("deserialize failed", e);
    }
  }
}
