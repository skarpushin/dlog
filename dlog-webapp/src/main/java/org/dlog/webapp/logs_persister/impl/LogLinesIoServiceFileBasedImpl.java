package org.dlog.webapp.logs_persister.impl;

import com.google.common.base.Preconditions;
import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.function.Function;
import java.util.stream.Stream;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import org.apache.commons.io.FileUtils;
import org.dlog.shared.dto.LogEventData;
import org.dlog.webapp.logs_persister.LogLinesIoService;
import org.dlog.webapp.utils.PostponedCall;
import org.dlog.webapp.utils.PostponedRun;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.summerb.utils.exceptions.ExceptionUtils;

public class LogLinesIoServiceFileBasedImpl implements LogLinesIoService {
  private final Logger log = LoggerFactory.getLogger(getClass());

  private final String basePath;
  private final Gson gson = new GsonBuilder().create();

  /**
   * Such cache is needed to optimize performance. We close streams using {@link #postponedClose}
   */
  private final Cache<String, OutputStream> outCache;

  private final PostponedCall<String, OutputStream> postponedClose =
      new PostponedCall<>(
          this::closeStream,
          LogsPersistServiceImpl.MAX_AGE,
          LogsPersistServiceImpl.MAINTENANCE_INTERVAL);

  private final Object syncRoot = new Object();

  /** We do not need syncRoot here because writes are supposed to be called single-threaded */
  private final PostponedRun postponedCloseTrigger =
      new PostponedRun(
          postponedClose::processNow,
          syncRoot,
          LogsPersistServiceImpl.MAX_AGE,
          LogsPersistServiceImpl.MAINTENANCE_INTERVAL);

  public LogLinesIoServiceFileBasedImpl(String basePath) {
    this.basePath = basePath;
    ensureParentDirReady(basePath);

    // TBD: Consider pulling out "3 seconds" to settings.
    outCache = CacheBuilder.newBuilder().expireAfterAccess(Duration.ofSeconds(3)).build();
  }

  private static void ensureParentDirReady(String basePath) {
    try {
      Path filePath = Paths.get(basePath);
      try {
        Files.createDirectories(filePath);
      } catch (IOException e) {
        throw new RuntimeException("Failed to create directories", e);
      }

      File testFile = new File(basePath, "test" + System.currentTimeMillis());
      try {
        FileUtils.write(testFile, "test", StandardCharsets.UTF_8);
        Preconditions.checkState(
            testFile.delete(), "Failed to delete file: %s", testFile.getAbsolutePath());
      } catch (Exception e) {
        throw new RuntimeException(
            "Failed to test create/delete file: " + testFile.getAbsolutePath(), e);
      }
    } catch (Throwable t) {
      throw new RuntimeException("Failed to ensure base path for logs: " + basePath, t);
    }
  }

  /**
   * @return OutputStream where to write log content. IMPORTANT: No need to close it! For
   *     performance reasons we handle closing such streams separately
   */
  private OutputStream getOutputStream(String traceId) {
    OutputStream ret;
    try {
      ret = outCache.getIfPresent(traceId);
      if (ret == null) {
        Path filePath = determinePathForTraceIdForWriting(traceId);
        ret =
            Files.newOutputStream(
                filePath,
                StandardOpenOption.CREATE,
                StandardOpenOption.WRITE,
                StandardOpenOption.APPEND);

        ret = new GZIPOutputStream(ret, 4096);

        outCache.put(traceId, ret);
      }
      postponedClose.postpone(traceId, ret);
    } catch (IOException e) {
      throw new RuntimeException("Failed to obtain OutputStream for traceId " + traceId, e);
    }

    return ret;
  }

  private Path determinePathForTraceIdForWriting(String traceId) {
    int i = 0;
    Path filePath;
    while ((filePath = determinePathForTraceId(traceId, i)).toFile().exists()) {
      i++;
    }
    return filePath;
  }

  @Override
  public void persistLogEvent(LogEventData dto) {
    try {
      synchronized (syncRoot) {
        OutputStream out = getOutputStream(dto.getTraceId());

        out.write(gson.toJson(dto).getBytes(StandardCharsets.UTF_8));
        out.write('\n');
        // NOTE: Do not flush! Otherwise, compressed stream will be corrupted

        postponedClose.processIfDue();
        postponedCloseTrigger.postpone();
      }

    } catch (Exception e) {
      throw new RuntimeException("Failed to persist log line", e);
    }
  }

  private Path determinePathForTraceId(String traceId, int shardIdx) {
    return shardIdx == 0 ? Path.of(basePath, traceId) : Path.of(basePath, traceId + "_" + shardIdx);
  }

  @Override
  public void delete(String traceId) {
    try {
      int i = 0;
      Path filePath;
      while ((filePath = determinePathForTraceId(traceId, i)).toFile().exists()) {
        Files.delete(filePath);
        i++;
      }
    } catch (NoSuchFileException ignored) {
      // totally fine
    } catch (IOException e) {
      throw new RuntimeException("Failed to delete log for traceId " + traceId, e);
    }
  }

  private void closeStream(String traceId, OutputStream outputStream) {
    try {
      outCache.invalidate(traceId);
      outputStream.flush();
      outputStream.close();
    } catch (IOException e) {
      // don't really care
    }
  }

  @Override
  public void pump(String traceId, Function<LogEventData, Boolean> consumer) {
    pumpJson(
        traceId,
        line -> {
          LogEventData dto;
          try {
            dto = gson.fromJson(line, LogEventData.class);
          } catch (Exception e) {
            log.debug(
                "Failed to deserialize line\n{}\nError messages: {}",
                line,
                ExceptionUtils.getAllMessagesRaw(e));
            return false;
          }
          return consumer.apply(dto);
        });
  }

  @Override
  public void pumpJson(String traceId, Function<String, Boolean> consumer) {
    int i = 0;
    Path filePath;
    while ((filePath = determinePathForTraceId(traceId, i)).toFile().exists()) {
      pumpLinesFromFile(consumer, filePath);
      i++;
    }
  }

  @Override
  public void deleteAll() {
    try (Stream<Path> pathStream = Files.walk(Paths.get(basePath))) {
      pathStream
          .filter(Files::isRegularFile)
          .forEach(
              path -> {
                try {
                  Files.delete(path);
                } catch (IOException e) {
                  log.warn("Failed to delete file: {}", path, e);
                }
              });
    } catch (IOException e) {
      log.warn("deleteAll failed within {}", basePath, e);
    }
  }

  private void pumpLinesFromFile(Function<String, Boolean> consumer, Path path) {
    try (InputStream is =
        new GZIPInputStream(Files.newInputStream(path, StandardOpenOption.READ), 4096)) {
      InputStreamReader inputStreamReader = new InputStreamReader(is, StandardCharsets.UTF_8);
      BufferedReader bufferedReader = new BufferedReader(inputStreamReader);
      String line;
      while ((line = bufferedReader.readLine()) != null) {
        try {
          if (!consumer.apply(line)) {
            // consumer decided to terminate traversing
            return;
          }
        } catch (Exception e) {
          log.warn("Consumer threw exception", e);
          return;
        }
      }
    } catch (EOFException eof) {
      // totally normal if file is still being written
    } catch (Exception e) {
      log.debug("Exception during reading log contents", e);
    }
  }
}
