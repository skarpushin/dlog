package org.dlog.webapp.logs_persister.impl;

import com.google.common.base.Preconditions;
import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import org.dlog.shared.dto.ExceptionDescription;
import org.dlog.shared.dto.LogEventData;
import org.dlog.shared.dto.StackTraceRow;
import org.dlog.webapp.db.SpanRowService;
import org.dlog.webapp.db.dao.ExceptionHashRowService;
import org.dlog.webapp.db.dao.ExceptionInstanceRowService;
import org.dlog.webapp.db.dao.SpanRowDao;
import org.dlog.webapp.db.rows.ExceptionHashRow;
import org.dlog.webapp.db.rows.ExceptionInstanceRow;
import org.dlog.webapp.db.rows.SpanRow;
import org.dlog.webapp.logs_persister.LogLinesIoService;
import org.dlog.webapp.logs_persister.LogsPersistService;
import org.dlog.webapp.metrics.LogEventsRateCounter;
import org.dlog.webapp.utils.PostponedCall;
import org.dlog.webapp.utils.PostponedRun;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.util.StringUtils;

/**
 * NOTE: In case we need to squeeze more performance out of it -- we can spin several threads where
 * each thread is processing own shard of trace IDs (shard bucket size can be determined by dividing
 * alphabet (see TraceIdGeneratorAlphaNumericImpl) by number of parallel threads)
 */
public class LogsPersistServiceImpl implements LogsPersistService {
  // the large this number is, the longer user will have to wait till some logs are obtainable
  public static final Duration MAX_AGE = Duration.ofSeconds(2);
  public static final Duration MAINTENANCE_INTERVAL = Duration.ofSeconds(2);
  private static final Logger log = LoggerFactory.getLogger(LogsPersistServiceImpl.class);

  private final SpanRowService spanRowService;
  private final LogLinesIoService logLinesIoService;
  private final SpanRowDao spanRowDao;
  private final ExceptionHashRowService exceptionHashRowService;
  private final ExceptionInstanceRowService exceptionInstanceRowService;
  private final LogEventsRateCounter logEventsRateCounter;

  /**
   * We use delayed persist here to improve performance by avoiding persistence of DB row each time
   * we get log line. Of course, we're risking to lose these updates on node crash, but logs are not
   * considered that valuable and node crash is actually quite unlikely to happen
   */
  private final PostponedCall<String, SpanRow> postponedPersist =
      new PostponedCall<>(this::persist, MAX_AGE, MAINTENANCE_INTERVAL);

  private final Object syncRoot = new Object();

  /** This is needed for case when no new logs are coming, and we want to flush pending changes */
  private final PostponedRun postponedPersistTrigger =
      new PostponedRun(postponedPersist::processNow, syncRoot, MAX_AGE, MAINTENANCE_INTERVAL);

  private final Cache<String, SpanRow> spansCache;

  public LogsPersistServiceImpl(
      SpanRowService spanRowService,
      LogLinesIoService logLinesIoService,
      SpanRowDao spanRowDao,
      ExceptionHashRowService exceptionHashRowService,
      ExceptionInstanceRowService exceptionInstanceRowService,
      LogEventsRateCounter logEventsRateCounter) {
    this.spanRowService = spanRowService;
    this.logLinesIoService = logLinesIoService;
    this.spanRowDao = spanRowDao;
    this.exceptionHashRowService = exceptionHashRowService;
    this.exceptionInstanceRowService = exceptionInstanceRowService;
    this.logEventsRateCounter = logEventsRateCounter;

    spansCache = CacheBuilder.newBuilder().expireAfterWrite(MAX_AGE).build();
  }

  /** WARNING: Must not be transactional due to delayed persist! */
  @Override
  public void persist(LogEventData dto) {
    Preconditions.checkArgument(StringUtils.hasText(dto.getTraceId()), "TraceId required");
    Preconditions.checkArgument(StringUtils.hasText(dto.getSpanId()), "SpanId required");
    Preconditions.checkArgument(
        !dto.getSpanId().equals(dto.getTraceId()) || dto.getParentSpanId() == null,
        "ParentSpanID must be null if SpanID == TraceID");
    Preconditions.checkArgument(StringUtils.hasText(dto.getServiceName()), "ServiceName required");
    Preconditions.checkArgument(
        StringUtils.hasText(dto.getServiceVersion()), "ServiceVersion required");

    // Count event arrival in real-time to be able to instantly report events rate
    logEventsRateCounter.recordEvent(System.currentTimeMillis());

    /*
     Uncomment for performance measurements:
        if (dto.getMessage().contains("STARTING") || dto.getMessage().contains("FINISHED")) {
          log.debug(dto.getMessage());
        }
    */

    synchronized (syncRoot) {
      new PersistOperation(dto).perform();
      postponedPersist.processIfDue();
      postponedPersistTrigger.postpone();
    }
  }

  private void persist(String spanId, SpanRow row) {
    try {
      spanRowDao.update(row);
    } catch (Exception e) {
      throw new RuntimeException("Persist failed for " + row, e);
    }
  }

  /**
   * Wrapping operation in command so that it would be easier for us to propagate cache changes upon
   * transaction completion
   */
  private class PersistOperation {
    private final LogEventData event;
    private final Map<String, SpanRow> spanUpdates = new HashMap<>();

    private PersistOperation(LogEventData event) {
      this.event = event;
      trimLongtextFieldsIfNeeded(event);
    }

    public void perform() {
      try {
        save();

        // update cache
        spanUpdates.values().forEach(x -> postponedPersist.postpone(x.getId(), x));
      } catch (Exception e) {
        if (!spanUpdates.isEmpty()) {
          // TBD: Add javadoc to explain why are we doing invalidate here??
          spanUpdates.keySet().forEach(spansCache::invalidate);
        }
        throw new RuntimeException("PersistOperation failed", e);
      }
    }

    private void trimLongtextFieldsIfNeeded(LogEventData dto) {
      if (dto.getServiceName() != null && dto.getServiceName().length() > 39) {
        dto.setServiceName(dto.getServiceName().substring(0, 38));
      }
      if (dto.getServiceVersion() != null && dto.getServiceVersion().length() > 30) {
        dto.setServiceVersion(dto.getServiceVersion().substring(0, 29));
      }
      if (dto.getNodeIp() != null && dto.getNodeIp().length() > 39) {
        dto.setNodeIp(dto.getNodeIp().substring(0, 38));
      }
      if (dto.getNodeName() != null && dto.getNodeName().length() > 39) {
        dto.setNodeName(dto.getNodeName().substring(0, 38));
      }
      if (dto.getAction() != null && dto.getAction().length() > 128) {
        dto.setAction(dto.getAction().substring(0, 127));
      }
      if (dto.getUser() != null && dto.getUser().length() > 50) {
        dto.setUser(dto.getUser().substring(0, 49));
      }
      if (dto.getIp() != null && dto.getIp().length() > 39) {
        dto.setIp(dto.getIp().substring(0, 438));
      }
    }

    private void save() {
      storeExceptionInfoIfAny();

      SpanRow row = findSpanRowById(event.getSpanId());
      if (row == null) {
        createNewSpan(event);
      } else {
        refreshSpan(row, event);
      }

      logLinesIoService.persistLogEvent(event);
    }

    /**
     * Stores exception information in separate DB tables
     *
     * <p>This method is not optimized because of the assumption that exceptions will not be as
     * frequent as usual log messages
     */
    private void storeExceptionInfoIfAny() {
      ExceptionHashRow builtExceptionHashRow = buildExceptionHashRow(event.getExceptionsChain());
      if (builtExceptionHashRow == null) {
        return;
      }

      ExceptionHashRow exceptionHashRow =
          exceptionHashRowService
              .query()
              .eq(ExceptionHashRow::getExceptionHash, builtExceptionHashRow.getExceptionHash())
              .findOne();
      if (exceptionHashRow == null) {
        exceptionHashRow = exceptionHashRowService.create(builtExceptionHashRow);
      } else {
        exceptionHashRow.setLastSeenAt(event.getTimeStamp());
        exceptionHashRow = exceptionHashRowService.update(exceptionHashRow);
      }

      ExceptionInstanceRow exceptionInstanceRow =
          buildExceptionInstanceRow(exceptionHashRow.getId());
      exceptionInstanceRowService.create(exceptionInstanceRow);
    }

    private ExceptionInstanceRow buildExceptionInstanceRow(Long exceptionId) {
      ExceptionInstanceRow ret = new ExceptionInstanceRow();
      ret.setAction(event.getAction());
      ret.setExceptionId(exceptionId);
      ret.setServiceName(event.getServiceName());
      ret.setServiceVersion(event.getServiceVersion());
      ret.setUserId(event.getUser());
      ret.setTraceId(event.getTraceId());
      ret.setSpanId(event.getSpanId());
      ret.setSeenAt(event.getTimeStamp());
      return ret;
    }

    private ExceptionHashRow buildExceptionHashRow(ExceptionDescription[] exceptionsChain) {
      if (exceptionsChain == null || exceptionsChain.length == 0) {
        return null;
      }

      try {
        // Build hash source WITHOUT messages: exception classes + stack trace rows
        StringBuilder hashSrc = new StringBuilder();
        StringBuilder stackTraceExample = new StringBuilder();
        StringBuilder messageChainExample = new StringBuilder();

        for (ExceptionDescription ex : exceptionsChain) {
          if (ex == null) {
            continue;
          }
          String exClass = ex.getExceptionClass();
          String exMsg = ex.getMessage();

          // For hash (no messages)
          if (exClass != null) {
            hashSrc.append(exClass);
          } else {
            hashSrc.append("<null>");
          }
          if (ex.getStackTrace() != null) {
            for (StackTraceRow row : ex.getStackTrace()) {
              if (row != null) {
                hashSrc.append(row);
              }
            }
          }

          // For examples (with messages)
          if (exClass != null || exMsg != null) {
            if (!stackTraceExample.isEmpty()) {
              stackTraceExample.append('\n');
            }
            stackTraceExample
                .append(exClass == null ? "<null>" : exClass)
                .append(": ")
                .append(exMsg == null ? "" : exMsg)
                .append('\n');
          }
          if (ex.getStackTrace() != null) {
            for (StackTraceRow row : ex.getStackTrace()) {
              if (row != null) {
                stackTraceExample.append("    ").append(row).append('\n');
              }
            }
          }

          if (!messageChainExample.isEmpty()) {
            messageChainExample.append(" -> ");
          }
          messageChainExample
              .append(lastName(ex))
              .append(" \"")
              .append(exMsg == null ? "(null)" : exMsg)
              .append("\"");
        }

        ExceptionHashRow ret = new ExceptionHashRow();
        ret.setExceptionHash(calculateHash(hashSrc));
        ret.setStackTraceExample(stackTraceExample.toString());
        ret.setMessageChainExample(messageChainExample.toString());
        ret.setLastSeenAt(event.getTimeStamp());
        return ret;
      } catch (Exception e) {
        throw new RuntimeException("Failed to build ExceptionHashRow", e);
      }
    }

    private static String lastName(ExceptionDescription ex) {
      if (!StringUtils.hasText(ex.getExceptionClass())) {
        return "(null)";
      }
      int lastDot = ex.getExceptionClass().lastIndexOf('.');
      if (lastDot == -1) {
        return ex.getExceptionClass();
      } else {
        return ex.getExceptionClass().substring(lastDot + 1);
      }
    }

    private static String calculateHash(StringBuilder hashSrc) throws NoSuchAlgorithmException {
      // Compute SHA-256 hash hex
      MessageDigest md = MessageDigest.getInstance("SHA-256");
      byte[] digest = md.digest(hashSrc.toString().getBytes(StandardCharsets.UTF_8));
      StringBuilder hex = new StringBuilder(digest.length * 2);
      for (byte b : digest) {
        String h = Integer.toHexString(b & 0xFF);
        if (h.length() == 1) hex.append('0');
        hex.append(h);
      }
      return hex.toString();
    }

    private void createNewSpan(LogEventData dto) {
      try {
        SpanRow ret = new SpanRow();
        ret.setId(dto.getSpanId());
        ret.setTraceId(dto.getTraceId());
        ret.setParentSpanId(dto.getParentSpanId());
        ret.setStartedAt(dto.getTimeStamp());
        ret.setFinishedAt(dto.getTimeStamp());
        ret.setServiceName(dto.getServiceName());
        ret.setServiceVersion(dto.getServiceVersion());
        ret.setNodeIp(dto.getNodeIp());
        ret.setNodeName(dto.getNodeName());
        ret.setAction(dto.getAction());
        ret.setUserId(dto.getUser());
        ret.setIp(dto.getIp());
        ret.setHasException(isHasException(dto));
        ret = spanRowService.create(ret);
        spanUpdates.put(ret.getId(), ret);
      } catch (Exception e) {
        throw new RuntimeException("Failed to create new span " + dto.getSpanId(), e);
      }
    }

    private boolean isHasException(LogEventData dto) {
      return dto.getExceptionsChain() != null && dto.getExceptionsChain().length > 0;
    }

    private void refreshSpan(SpanRow row, LogEventData dto) {
      if (!propagateFieldsIfNeeded(dto, row)) {
        // this is actually unlikely because at least timestamp supposed to change
        return;
      }

      // NOTE: Not updating right away, letting Cache Removal Listener handle this
      // spanRowDao.update(row);
      spanUpdates.put(row.getId(), row);
    }

    private SpanRow findSpanRowById(String spanId) {
      SpanRow ret = spansCache.getIfPresent(spanId);
      if (ret == null) {
        ret = spanRowService.findById(spanId);
        if (ret != null) {
          spansCache.put(spanId, ret);
        }
      }
      return ret;
    }

    private boolean propagateFieldsIfNeeded(LogEventData from, SpanRow to) {
      boolean isChanged = false;
      if (to.getStartedAt() == -1 || from.getTimeStamp() < to.getStartedAt()) {
        to.setStartedAt(from.getTimeStamp());
        isChanged = true;
      }
      if (to.getFinishedAt() == -1 || from.getTimeStamp() > to.getFinishedAt()) {
        to.setFinishedAt(from.getTimeStamp());
        isChanged = true;
      }
      if (!StringUtils.hasText(to.getNodeName()) && StringUtils.hasText(from.getNodeName())) {
        to.setNodeName(from.getNodeName());
        isChanged = true;
      }
      if (!StringUtils.hasText(to.getNodeIp()) && StringUtils.hasText(from.getNodeIp())) {
        to.setNodeIp(from.getNodeIp());
        isChanged = true;
      }
      if (!StringUtils.hasText(to.getAction()) && StringUtils.hasText(from.getAction())) {
        to.setAction(from.getAction());
        isChanged = true;
      }
      if (!StringUtils.hasText(to.getUserId()) && StringUtils.hasText(from.getUser())) {
        to.setUserId(from.getUser());
        isChanged = true;
      }
      if (!StringUtils.hasText(to.getIp()) && StringUtils.hasText(from.getIp())) {
        to.setIp(from.getIp());
        isChanged = true;
      }
      if (!to.isHasException() && isHasException(from)) {
        to.setHasException(true);
        isChanged = true;
      }
      return isChanged;
    }
  }
}
