package org.dlog.webapp.logs_persister.impl;

import com.google.common.base.Preconditions;
import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.dlog.shared.Actions;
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
import org.dlog.webapp.logs_persister.ExceptionHashCalculator;
import org.dlog.webapp.logs_persister.LogLinesIoService;
import org.dlog.webapp.logs_persister.LogsPersistService;
import org.dlog.webapp.logs_persister.OwnCodePackages;
import org.dlog.webapp.metrics.LogEventsRateCounter;
import org.dlog.webapp.utils.IdleTrigger;
import org.dlog.webapp.utils.KeyedDebouncingCaller;
import org.dlog.webapp.utils.TraceIdShards;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.util.StringUtils;
import org.summerb.utils.exceptions.ExceptionUtils;
import org.summerb.validation.ValidationException;
import org.summerb.validation.errors.DuplicateRecord;

/**
 * Persists log events into span rows, exception tables, and line files.
 *
 * <p>Internal state is sharded by trace id: every event of one trace is always handled by the same
 * shard. Each shard owns an independent lock, span cache, and postponed-maintenance state, so
 * events of different traces can be persisted concurrently instead of serializing on a single lock.
 * {@link #persist(LogEventData)} handles one event through its shard; {@link
 * #persistAll(Collection)} additionally amortizes one lock acquisition and one maintenance check
 * over all same-shard events of a batch.
 */
public class LogsPersistServiceImpl implements LogsPersistService {
  // the large this number is, the longer user will have to wait till some logs are obtainable
  public static final Duration MAX_AGE = Duration.ofSeconds(2);
  public static final Duration MAINTENANCE_INTERVAL = Duration.ofSeconds(2);

  /** Default number of trace-id shards used when none is configured explicitly. */
  public static final int DEFAULT_SHARDS = 4;

  private static final Logger log = LoggerFactory.getLogger(LogsPersistServiceImpl.class);

  private final SpanRowService spanRowService;
  private final LogLinesIoService logLinesIoService;
  private final SpanRowDao spanRowDao;
  private final ExceptionHashRowService exceptionHashRowService;
  private final ExceptionInstanceRowService exceptionInstanceRowService;
  private final LogEventsRateCounter logEventsRateCounter;
  private final ExceptionHashCalculator exceptionHashCalculator;
  private final OwnCodePackages ownCodePackages;
  private final Shard[] shards;

  /**
   * Cache of known exception hashes to their DB rows.
   *
   * <p>A hit means the exception hash row already exists in DB, so no SELECT is needed and the
   * cached row's id can be used directly for the instance insert. Cached rows are only read (their
   * id is reused); the lastSeenAt refresh is deferred, so no caller mutates a shared row.
   */
  private final Cache<String, ExceptionHashRow> exceptionHashRowCache =
      CacheBuilder.newBuilder().expireAfterWrite(MAX_AGE).build();

  public LogsPersistServiceImpl(
      SpanRowService spanRowService,
      LogLinesIoService logLinesIoService,
      SpanRowDao spanRowDao,
      ExceptionHashRowService exceptionHashRowService,
      ExceptionInstanceRowService exceptionInstanceRowService,
      LogEventsRateCounter logEventsRateCounter) {
    this(
        spanRowService,
        logLinesIoService,
        spanRowDao,
        exceptionHashRowService,
        exceptionInstanceRowService,
        logEventsRateCounter,
        DEFAULT_SHARDS);
  }

  public LogsPersistServiceImpl(
      SpanRowService spanRowService,
      LogLinesIoService logLinesIoService,
      SpanRowDao spanRowDao,
      ExceptionHashRowService exceptionHashRowService,
      ExceptionInstanceRowService exceptionInstanceRowService,
      LogEventsRateCounter logEventsRateCounter,
      int shards) {
    this(
        spanRowService,
        logLinesIoService,
        spanRowDao,
        exceptionHashRowService,
        exceptionInstanceRowService,
        logEventsRateCounter,
        new ExceptionHashCalculatorImpl(),
        OwnCodePackages.none(),
        shards);
  }

  public LogsPersistServiceImpl(
      SpanRowService spanRowService,
      LogLinesIoService logLinesIoService,
      SpanRowDao spanRowDao,
      ExceptionHashRowService exceptionHashRowService,
      ExceptionInstanceRowService exceptionInstanceRowService,
      LogEventsRateCounter logEventsRateCounter,
      ExceptionHashCalculator exceptionHashCalculator,
      int shards) {
    this(
        spanRowService,
        logLinesIoService,
        spanRowDao,
        exceptionHashRowService,
        exceptionInstanceRowService,
        logEventsRateCounter,
        exceptionHashCalculator,
        OwnCodePackages.none(),
        shards);
  }

  public LogsPersistServiceImpl(
      SpanRowService spanRowService,
      LogLinesIoService logLinesIoService,
      SpanRowDao spanRowDao,
      ExceptionHashRowService exceptionHashRowService,
      ExceptionInstanceRowService exceptionInstanceRowService,
      LogEventsRateCounter logEventsRateCounter,
      ExceptionHashCalculator exceptionHashCalculator,
      OwnCodePackages ownCodePackages,
      int shards) {
    Preconditions.checkArgument(shards >= 1, "shards must be >= 1");
    this.spanRowService = spanRowService;
    this.logLinesIoService = logLinesIoService;
    this.spanRowDao = spanRowDao;
    this.exceptionHashRowService = exceptionHashRowService;
    this.exceptionInstanceRowService = exceptionInstanceRowService;
    this.logEventsRateCounter = logEventsRateCounter;
    this.exceptionHashCalculator = exceptionHashCalculator;
    this.ownCodePackages = ownCodePackages;

    this.shards = new Shard[shards];
    for (int i = 0; i < shards; i++) {
      this.shards[i] = new Shard();
    }
  }

  /** WARNING: Must not be transactional due to delayed persist! */
  @Override
  public void persist(LogEventData dto) {
    validateEvent(dto);

    // Count event arrival in real-time to be able to instantly report events rate
    logEventsRateCounter.recordEvent(System.currentTimeMillis());

    Shard shard = shards[TraceIdShards.shardFor(dto.getTraceId(), shards.length)];
    synchronized (shard.syncRoot) {
      new PersistOperation(shard, dto).perform();
      shard.processMaintenanceIfDue();
    }
  }

  @Override
  public void persistAll(Collection<LogEventData> events) {
    if (events == null || events.isEmpty()) {
      return;
    }

    // Group events by shard so each shard's lock is acquired at most once per batch. Events of one
    // shard keep their relative order, which preserves per-trace ordering.
    Map<Integer, List<LogEventData>> eventsByShard = new HashMap<>();
    for (LogEventData event : events) {
      validateEvent(event);
      // Count event arrival in real-time to be able to instantly report events rate
      logEventsRateCounter.recordEvent(System.currentTimeMillis());
      eventsByShard
          .computeIfAbsent(
              TraceIdShards.shardFor(event.getTraceId(), shards.length), k -> new ArrayList<>())
          .add(event);
    }

    for (Map.Entry<Integer, List<LogEventData>> shardBatch : eventsByShard.entrySet()) {
      Shard shard = shards[shardBatch.getKey()];
      synchronized (shard.syncRoot) {
        // Events are processed independently: one failing event does not drop the rest of the
        // batch, mirroring the single-event behavior of the inbound handler.
        for (LogEventData event : shardBatch.getValue()) {
          try {
            new PersistOperation(shard, event).perform();
          } catch (RuntimeException e) {
            log.warn("Persist failed for trace {}", event.getTraceId(), e);
          }
        }
        shard.processMaintenanceIfDue();
      }
    }
  }

  private static void validateEvent(LogEventData dto) {
    Preconditions.checkArgument(StringUtils.hasText(dto.getTraceId()), "TraceId required");
    Preconditions.checkArgument(StringUtils.hasText(dto.getSpanId()), "SpanId required");
    Preconditions.checkArgument(
        !dto.getSpanId().equals(dto.getTraceId()) || dto.getParentSpanId() == null,
        "ParentSpanID must be null if SpanID == TraceID");
    Preconditions.checkArgument(StringUtils.hasText(dto.getServiceName()), "ServiceName required");
    Preconditions.checkArgument(
        StringUtils.hasText(dto.getServiceVersion()), "ServiceVersion required");
  }

  private void persist(String spanId, SpanRow row) {
    try {
      spanRowDao.update(row);
    } catch (Exception e) {
      throw new RuntimeException("Persist failed for " + row, e);
    }
  }

  /**
   * Creates the given exception hash row, or, when the same hash was concurrently created by
   * another shard or another application instance, loads and returns the existing row instead.
   *
   * <p>Duplicate detection (see the integration test for the verified per-dialect behavior):
   * PostgreSQL's translator surfaces a violated unique constraint as a {@link ValidationException}
   * carrying a {@link DuplicateRecord} error. MariaDB's translator only recognizes indexes named
   * after SummerB's {@code *_UNIQUE} convention (ours is {@code ux_exception_hash}), so there the
   * violation stays untranslated and a {@link DuplicateKeyException} appears in the cause chain.
   * {@link #isDuplicateRecordError(Throwable)} accepts either signal; any other failure is
   * considered genuine and is rethrown, and so is the original failure if the follow-up lookup
   * finds no row.
   */
  private ExceptionHashRow createOrAdoptExistingRow(
      String exceptionHash, ExceptionHashRow builtExceptionHashRow) {
    try {
      return exceptionHashRowService.create(builtExceptionHashRow);
    } catch (RuntimeException e) {
      if (!isDuplicateRecordError(e)) {
        throw e;
      }
      ExceptionHashRow winner =
          exceptionHashRowService
              .query()
              .eq(ExceptionHashRow::getExceptionHash, exceptionHash)
              .findOne();
      if (winner == null) {
        // Not actually a duplicate-key situation; surface the original failure
        throw e;
      }
      log.info(
          "Exception hash {} was registered concurrently by another shard/node; adopted existing row",
          exceptionHash);
      return winner;
    }
  }

  private static boolean isDuplicateRecordError(Throwable e) {
    ValidationException validationException =
        ExceptionUtils.findExceptionOfType(e, ValidationException.class);
    if (validationException != null && validationException.hasErrorOfType(DuplicateRecord.class)) {
      return true;
    }
    return ExceptionUtils.findExceptionOfType(e, DuplicateKeyException.class) != null;
  }

  private void updateExceptionLastSeen(String exceptionHash, Long lastSeenAt) {
    try {
      ExceptionHashRow row =
          exceptionHashRowService
              .query()
              .eq(ExceptionHashRow::getExceptionHash, exceptionHash)
              .findOne();
      if (row == null) {
        return;
      }
      row.setLastSeenAt(lastSeenAt);
      exceptionHashRowService.update(row);
    } catch (Exception e) {
      // lastSeenAt is a best-effort freshness marker; failure to refresh it must not affect
      // event persistence
      log.warn("Failed to refresh lastSeenAt for exception hash {}", exceptionHash, e);
    }
  }

  /**
   * Per-shard persistence state.
   *
   * <p>Each shard owns the synchronization root and the deferred-maintenance machinery previously
   * shared by all events, so hot traces serialize only against traces mapping to the same shard.
   */
  private final class Shard {
    private final Object syncRoot = new Object();

    /**
     * We use delayed persist here to improve performance by avoiding persistence of DB row each
     * time we get log line. Of course, we're risking to lose these updates on node crash, but logs
     * are not considered that valuable and node crash is actually quite unlikely to happen
     */
    private final KeyedDebouncingCaller<String, SpanRow> postponedPersist =
        new KeyedDebouncingCaller<>(
            LogsPersistServiceImpl.this::persist, MAX_AGE, MAINTENANCE_INTERVAL);

    /**
     * Flushes expired {@link #postponedPersist} items when this shard stops receiving events. While
     * events arrive, {@link #processMaintenanceIfDue()} flushes them and keeps postponing this
     * trigger, so it only fires after {@link #MAX_AGE} of inactivity.
     */
    private final IdleTrigger postponedPersistTrigger =
        new IdleTrigger(postponedPersist::processExpired, syncRoot, MAX_AGE, MAINTENANCE_INTERVAL);

    /**
     * Defers the exception hash row lastSeenAt refresh so a burst of the same exception costs one
     * UPDATE per MAX_AGE window instead of one per event.
     */
    private final KeyedDebouncingCaller<String, Long> postponedExceptionLastSeen =
        new KeyedDebouncingCaller<>(
            LogsPersistServiceImpl.this::updateExceptionLastSeen, MAX_AGE, MAINTENANCE_INTERVAL);

    /**
     * Flushes expired {@link #postponedExceptionLastSeen} items when this shard stops receiving
     * events. While events arrive, {@link #processMaintenanceIfDue()} flushes them and keeps
     * postponing this trigger, so it only fires after {@link #MAX_AGE} of inactivity.
     */
    private final IdleTrigger postponedExceptionLastSeenTrigger =
        new IdleTrigger(
            postponedExceptionLastSeen::processExpired, syncRoot, MAX_AGE, MAINTENANCE_INTERVAL);

    private final Cache<String, SpanRow> spansCache =
        CacheBuilder.newBuilder().expireAfterWrite(MAX_AGE).build();

    /** Runs due deferred maintenance; must be called while holding {@link #syncRoot}. */
    private void processMaintenanceIfDue() {
      postponedPersist.processIfDue();
      postponedPersistTrigger.postpone();
      postponedExceptionLastSeen.processIfDue();
      postponedExceptionLastSeenTrigger.postpone();
    }
  }

  /**
   * Wrapping operation in command so that it would be easier for us to propagate cache changes upon
   * transaction completion
   */
  private class PersistOperation {
    private final Shard shard;
    private final LogEventData event;
    private final Map<String, SpanRow> spanUpdates = new HashMap<>();

    private PersistOperation(Shard shard, LogEventData event) {
      this.shard = shard;
      this.event = event;
      trimLongtextFieldsIfNeeded(event);
    }

    public void perform() {
      try {
        save();

        // update cache
        spanUpdates.values().forEach(x -> shard.postponedPersist.postpone(x.getId(), x));
      } catch (Exception e) {
        if (!spanUpdates.isEmpty()) {
          // TBD: Add javadoc to explain why are we doing invalidate here??
          spanUpdates.keySet().forEach(shard.spansCache::invalidate);
        }
        throw new RuntimeException("PersistOperation failed", e);
      }
    }

    private void trimLongtextFieldsIfNeeded(LogEventData dto) {
      if (dto.getServiceName() != null && dto.getServiceName().length() > 39) {
        dto.setServiceName(dto.getServiceName().substring(0, 39));
      }
      if (dto.getServiceVersion() != null && dto.getServiceVersion().length() > 30) {
        dto.setServiceVersion(dto.getServiceVersion().substring(0, 30));
      }
      if (dto.getNodeIp() != null && dto.getNodeIp().length() > 39) {
        dto.setNodeIp(dto.getNodeIp().substring(0, 39));
      }
      if (dto.getNodeName() != null && dto.getNodeName().length() > 39) {
        dto.setNodeName(dto.getNodeName().substring(0, 39));
      }
      if (dto.getAction() != null && dto.getAction().length() > 128) {
        dto.setAction(dto.getAction().substring(0, 128));
      }
      if (dto.getUser() != null && dto.getUser().length() > 50) {
        dto.setUser(dto.getUser().substring(0, 50));
      }
      if (dto.getIp() != null && dto.getIp().length() > 39) {
        dto.setIp(dto.getIp().substring(0, 39));
      }
      if (dto.getTenantId() != null && dto.getTenantId().length() > 36) {
        dto.setTenantId(dto.getTenantId().substring(0, 36));
      }
    }

    private void save() {
      storeExceptionInfoIfAny();

      SpanRow row = findSpanRowById(event.getSpanId());
      if (row == null) {
        row = createNewSpan(event);
      } else {
        refreshSpan(row, event);
      }

      logLinesIoService.persistLogEvent(event, row.getBucket());
    }

    /**
     * Stores exception information in separate DB tables.
     *
     * <p>Known exception hashes (present in {@link #exceptionHashRowCache}) cost no SELECT and no
     * immediate UPDATE: the cached row's id is reused for the instance insert and the lastSeenAt
     * refresh is deferred to at most one UPDATE per MAX_AGE window per shard. A first-seen hash
     * still does one lookup or one insert to seed the cache.
     */
    private void storeExceptionInfoIfAny() {
      ExceptionHashRow builtExceptionHashRow = buildExceptionHashRow(event.getExceptionsChain());
      if (builtExceptionHashRow == null) {
        return;
      }
      String exceptionHash = builtExceptionHashRow.getExceptionHash();

      Long exceptionId;
      ExceptionHashRow knownRow = exceptionHashRowCache.getIfPresent(exceptionHash);
      if (knownRow != null) {
        exceptionId = knownRow.getId();
      } else {
        ExceptionHashRow existing =
            exceptionHashRowService
                .query()
                .eq(ExceptionHashRow::getExceptionHash, exceptionHash)
                .findOne();
        if (existing == null) {
          ExceptionHashRow created = createOrAdoptExistingRow(exceptionHash, builtExceptionHashRow);
          exceptionHashRowCache.put(exceptionHash, created);
          exceptionId = created.getId();
        } else {
          exceptionHashRowCache.put(exceptionHash, existing);
          exceptionId = existing.getId();
        }
      }
      shard.postponedExceptionLastSeen.postpone(exceptionHash, event.getTimeStamp());

      ExceptionInstanceRow exceptionInstanceRow = buildExceptionInstanceRow(exceptionId);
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
        ExceptionHashCalculator.Result analysis =
            exceptionHashCalculator.calculate(exceptionsChain, ownCodePackages.get());
        List<List<StackTraceRow>> ownCodeFrames = analysis.ownCodeFrames();
        // Only exceptions with own code frames in the stack trace get a filtered example, the hash
        // of the rest is calculated the fallback way
        boolean ownCodeMode = ownCodeFrames.stream().anyMatch(frames -> !frames.isEmpty());

        // Examples use the raw, as-seen names so they stay human-readable
        StringBuilder stackTraceExample = new StringBuilder();
        StringBuilder filteredStackTraceExample = new StringBuilder();
        StringBuilder messageChainExample = new StringBuilder();

        int exceptionIndex = 0;
        for (ExceptionDescription ex : exceptionsChain) {
          if (ex == null) {
            continue;
          }

          appendExampleHeader(stackTraceExample, ex);
          if (ex.getStackTrace() != null) {
            for (StackTraceRow row : ex.getStackTrace()) {
              if (row != null) {
                stackTraceExample.append("    ").append(row).append('\n');
              }
            }
          }

          if (ownCodeMode) {
            appendExampleHeader(filteredStackTraceExample, ex);
            for (StackTraceRow row : ownCodeFrames.get(exceptionIndex)) {
              filteredStackTraceExample.append("    ").append(row).append('\n');
            }
          }
          exceptionIndex++;

          if (!messageChainExample.isEmpty()) {
            messageChainExample.append(" -> ");
          }
          messageChainExample
              .append(lastName(ex))
              .append(" \"")
              .append(ex.getMessage() == null ? "(null)" : ex.getMessage())
              .append("\"");
        }

        ExceptionHashRow ret = new ExceptionHashRow();
        ret.setExceptionHash(analysis.exceptionHash());
        ret.setStackTraceExample(stackTraceExample.toString());
        ret.setFilteredStackTraceExample(ownCodeMode ? filteredStackTraceExample.toString() : null);
        ret.setMessageChainExample(messageChainExample.toString());
        ret.setLastSeenAt(event.getTimeStamp());
        return ret;
      } catch (Exception e) {
        throw new RuntimeException("Failed to build ExceptionHashRow", e);
      }
    }

    /**
     * Adds the exception's {@code "class: message"} header line to a stack trace example, after a
     * blank line if the example already has content. An exception with neither class nor message
     * has no header.
     */
    private static void appendExampleHeader(StringBuilder example, ExceptionDescription ex) {
      String exClass = ex.getExceptionClass();
      String exMsg = ex.getMessage();
      if (exClass == null && exMsg == null) {
        return;
      }
      if (!example.isEmpty()) {
        example.append('\n');
      }
      example
          .append(exClass == null ? "<null>" : exClass)
          .append(": ")
          .append(exMsg == null ? "" : exMsg)
          .append('\n');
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

    private SpanRow createNewSpan(LogEventData dto) {
      try {
        SpanRow ret = new SpanRow();
        ret.setId(dto.getSpanId());
        ret.setTraceId(dto.getTraceId());
        ret.setParentSpanId(dto.getParentSpanId());
        ret.setStartedAt(dto.getTimeStamp());
        ret.setFinishedAt(dto.getTimeStamp());
        ret.setBucket(resolveBucket(dto));
        ret.setServiceName(dto.getServiceName());
        ret.setServiceVersion(dto.getServiceVersion());
        ret.setNodeIp(dto.getNodeIp());
        ret.setNodeName(dto.getNodeName());
        ret.setAction(dto.getAction());
        ret.setUserId(dto.getUser());
        ret.setIp(dto.getIp());
        ret.setTenantId(dto.getTenantId());
        ret.setHasException(isHasException(dto));
        ret.setNoTraceId(isNoTraceId(dto));
        ret = spanRowService.create(ret);
        spanUpdates.put(ret.getId(), ret);
        return ret;
      } catch (Exception e) {
        throw new RuntimeException("Failed to create new span " + dto.getSpanId(), e);
      }
    }

    private long resolveBucket(LogEventData dto) {
      if (StringUtils.hasText(dto.getParentSpanId())) {
        SpanRow parent = findSpanRowById(dto.getParentSpanId());
        if (parent != null) {
          return parent.getBucket();
        }
      }

      Long traceBucket = spanRowService.findTraceBucket(dto.getTraceId());
      if (traceBucket != null) {
        return traceBucket;
      }
      return dto.getTimeStamp();
    }

    private boolean isHasException(LogEventData dto) {
      return dto.getExceptionsChain() != null && dto.getExceptionsChain().length > 0;
    }

    private static boolean isNoTraceId(LogEventData dto) {
      return dto.getAction() != null && dto.getAction().startsWith(Actions.NO_TRACE_ID_PREFIX);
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
      SpanRow ret = shard.spansCache.getIfPresent(spanId);
      if (ret == null) {
        ret = spanRowService.findById(spanId);
        if (ret != null) {
          shard.spansCache.put(spanId, ret);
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
      if (!StringUtils.hasText(to.getTenantId()) && StringUtils.hasText(from.getTenantId())) {
        to.setTenantId(from.getTenantId());
        isChanged = true;
      }
      if (!to.isHasException() && isHasException(from)) {
        to.setHasException(true);
        isChanged = true;
      }
      if (!to.isNoTraceId() && isNoTraceId(from)) {
        to.setNoTraceId(true);
        isChanged = true;
      }
      return isChanged;
    }
  }
}
