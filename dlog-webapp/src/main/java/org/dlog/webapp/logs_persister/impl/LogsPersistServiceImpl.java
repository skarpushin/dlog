package org.dlog.webapp.logs_persister.impl;

import com.google.common.base.Preconditions;
import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.dlog.shared.Actions;
import org.dlog.shared.dto.ExceptionDescription;
import org.dlog.shared.dto.LogEventData;
import org.dlog.shared.dto.StackTraceRow;
import org.dlog.webapp.db.SpanRowService;
import org.dlog.webapp.db.dao.ExceptionHashRowService;
import org.dlog.webapp.db.dao.ExceptionInstanceRowDao;
import org.dlog.webapp.db.dao.ExceptionInstanceRowService;
import org.dlog.webapp.db.dao.SpanRowDao;
import org.dlog.webapp.db.rows.ExceptionHashRow;
import org.dlog.webapp.db.rows.ExceptionInstanceRow;
import org.dlog.webapp.db.rows.SpanRow;
import org.dlog.webapp.logs_persister.ExceptionHashCalculator;
import org.dlog.webapp.logs_persister.LogLinesIoService;
import org.dlog.webapp.logs_persister.LogsPersistListener;
import org.dlog.webapp.logs_persister.LogsPersistService;
import org.dlog.webapp.logs_persister.OwnCodePackages;
import org.dlog.webapp.logs_persister.PersistThreads;
import org.dlog.webapp.logs_persister.PersistedEvent;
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
 * Persists log events into span rows, exception tables, and the file shards of log lines.
 *
 * <p>Internal state is sharded by trace id: every event of one trace is always handled by the same
 * shard. Each shard owns an independent lock, span cache, and postponed-maintenance state, so
 * events of different traces can be persisted concurrently instead of serializing on a single lock.
 *
 * <p>The events which one call hands over for one shard are persisted as one batch: the exception
 * hashes and the span rows of the batch are looked up and written with one statement per kind, and
 * the log lines are stored one event after the other. An event fails alone when its hash cannot be
 * built or registered or its log line cannot be stored. The rows of a batch write which fails are
 * written one by one, so that an event fails alone there too, exactly as it does when it is
 * persisted on its own. The refresh of a span row by its events is postponed like before, and the
 * refreshes which are due at the same time are written with one statement batch.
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
  private final ExceptionInstanceRowDao exceptionInstanceRowDao;
  private final LogEventsRateCounter logEventsRateCounter;
  private final ExceptionHashCalculator exceptionHashCalculator;
  private final OwnCodePackages ownCodePackages;
  private final LogsPersistListener logsPersistListener;
  private final Shard[] shards;

  /**
   * Caches the known exception hashes to their DB rows.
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
      ExceptionInstanceRowDao exceptionInstanceRowDao,
      LogEventsRateCounter logEventsRateCounter,
      ExceptionHashCalculator exceptionHashCalculator,
      OwnCodePackages ownCodePackages,
      LogsPersistListener logsPersistListener,
      int shards) {
    Preconditions.checkArgument(shards >= 1, "shards must be >= 1");
    Preconditions.checkArgument(
        logsPersistListener != null, "logsPersistListener must not be null");
    this.spanRowService = spanRowService;
    this.logLinesIoService = logLinesIoService;
    this.spanRowDao = spanRowDao;
    this.exceptionHashRowService = exceptionHashRowService;
    this.exceptionInstanceRowService = exceptionInstanceRowService;
    this.exceptionInstanceRowDao = exceptionInstanceRowDao;
    this.logEventsRateCounter = logEventsRateCounter;
    this.exceptionHashCalculator = exceptionHashCalculator;
    this.ownCodePackages = ownCodePackages;
    this.logsPersistListener = logsPersistListener;

    this.shards = new Shard[shards];
    for (int i = 0; i < shards; i++) {
      this.shards[i] = new Shard(i);
    }
  }

  /** Must not be transactional because the persist of updates is delayed. */
  @Override
  public void persist(LogEventData dto) {
    validateEvent(dto);

    // Count event arrival in real-time to be able to instantly report events rate
    logEventsRateCounter.recordEvent(System.currentTimeMillis());

    Shard shard = shards[TraceIdShards.shardFor(dto.getTraceId(), shards.length)];
    synchronized (shard.syncRoot) {
      new ShardBatch(shard, List.of(dto)).persistEventsOrThrow();
      shard.flushDeferredUpdatesIfDue();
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
        new ShardBatch(shard, shardBatch.getValue()).persistEventsIndependently();
        shard.flushDeferredUpdatesIfDue();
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

  /** Writes the postponed refresh of one span row and reports the written row. */
  private void persist(String spanId, SpanRow row) {
    try {
      spanRowDao.update(row);
    } catch (Exception e) {
      throw new RuntimeException("Persist failed for " + row, e);
    }
    logsPersistListener.spanRowsWritten(List.of(row));
  }

  /** Writes the postponed refreshes which are due at the same time and reports the written rows. */
  private void persistAll(Map<String, SpanRow> spanRows) {
    List<SpanRow> rows = new ArrayList<>(spanRows.values());
    spanRowDao.updateAll(rows);
    logsPersistListener.spanRowsWritten(rows);
  }

  /**
   * Creates the given exception hash row, or, when the same hash was concurrently created by
   * another shard or another application instance, loads and returns the existing row instead.
   *
   * <p>Duplicate detection (see the integration test for the verified per-dialect behavior) works
   * as follows. PostgreSQL's translator surfaces a violated unique constraint as a {@link
   * ValidationException} carrying a {@link DuplicateRecord} error. MariaDB's translator only
   * recognizes indexes named after SummerB's {@code *_UNIQUE} convention (ours is {@code
   * ux_exception_hash}), so there the violation stays untranslated and a {@link
   * DuplicateKeyException} appears in the cause chain. {@link #isDuplicateRecordError(Throwable)}
   * accepts either signal; any other failure is considered genuine and is rethrown, and so is the
   * original failure if the follow-up lookup finds no row.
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

  /**
   * Refreshes the last seen time of the exception hash. The refresh is a best-effort freshness
   * marker: a failure is logged and does not reach the caller, so that it cannot fail the
   * persistence of other events. The next event of the same exception refreshes the time again.
   */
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
      log.warn("Failed to refresh lastSeenAt for exception hash {}", exceptionHash, e);
    }
  }

  private static void trimLongtextFieldsIfNeeded(LogEventData dto) {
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

  /**
   * Builds the exception hash row of an exception chain, without its id: the hash, the examples and
   * the time of the event. Returns {@code null} when the chain holds no exception.
   */
  private ExceptionHashRow buildExceptionHashRow(LogEventData event) {
    ExceptionDescription[] exceptionsChain = event.getExceptionsChain();
    if (exceptionsChain == null || exceptionsChain.length == 0) {
      return null;
    }

    try {
      // Only exceptions with own code frames in the stack trace get a filtered example
      List<List<StackTraceRow>> ownCodeFrames = ownCodeFramesOfEach(exceptionsChain);

      // Examples use the raw, as-seen names so they stay human-readable
      ExceptionHashRow ret = new ExceptionHashRow();
      ret.setExceptionHash(exceptionHashCalculator.calculateExceptionHash(exceptionsChain));
      ret.setStackTraceExample(stackTraceExampleOf(exceptionsChain));
      ret.setFilteredStackTraceExample(
          ownCodeFrames.stream().anyMatch(frames -> !frames.isEmpty())
              ? filteredStackTraceExampleOf(exceptionsChain, ownCodeFrames)
              : null);
      ret.setMessageChainExample(messageChainExampleOf(exceptionsChain));
      ret.setLastSeenAt(event.getTimeStamp());
      return ret;
    } catch (Exception e) {
      throw new RuntimeException("Failed to build ExceptionHashRow", e);
    }
  }

  /** Finds the own code frames of every non-null exception of the chain, in chain order. */
  private List<List<StackTraceRow>> ownCodeFramesOfEach(ExceptionDescription[] exceptionsChain) {
    List<String> basePackages = ownCodePackages.getBasePackages();
    List<List<StackTraceRow>> ret = new ArrayList<>();
    for (ExceptionDescription ex : exceptionsChain) {
      if (ex != null) {
        ret.add(exceptionHashCalculator.findOwnCodeFrames(ex, basePackages));
      }
    }
    return ret;
  }

  /** Builds the example that shows every stack trace row of every exception of the chain. */
  private static String stackTraceExampleOf(ExceptionDescription[] exceptionsChain) {
    StringBuilder example = new StringBuilder();
    for (ExceptionDescription ex : exceptionsChain) {
      if (ex == null) {
        continue;
      }
      appendExampleHeader(example, ex);
      appendRows(example, ex.getStackTrace());
    }
    return example.toString();
  }

  /**
   * Builds the example that shows only the own code frames of every exception of the chain.
   *
   * @param ownCodeFrames own code frames of every non-null exception of the chain, in order
   */
  private static String filteredStackTraceExampleOf(
      ExceptionDescription[] exceptionsChain, List<List<StackTraceRow>> ownCodeFrames) {
    StringBuilder example = new StringBuilder();
    int exceptionIndex = 0;
    for (ExceptionDescription ex : exceptionsChain) {
      if (ex == null) {
        continue;
      }
      appendExampleHeader(example, ex);
      appendRows(example, ownCodeFrames.get(exceptionIndex));
      exceptionIndex++;
    }
    return example.toString();
  }

  /**
   * Builds the example that lists every exception of the chain as its simple class name followed by
   * its message.
   */
  private static String messageChainExampleOf(ExceptionDescription[] exceptionsChain) {
    StringBuilder example = new StringBuilder();
    for (ExceptionDescription ex : exceptionsChain) {
      if (ex == null) {
        continue;
      }
      if (!example.isEmpty()) {
        example.append(" -> ");
      }
      example
          .append(simpleClassName(ex))
          .append(" \"")
          .append(ex.getMessage() == null ? "(null)" : ex.getMessage())
          .append("\"");
    }
    return example.toString();
  }

  /** Appends the rows to the example as indented lines, one line per row. */
  private static void appendRows(StringBuilder example, StackTraceRow[] rows) {
    if (rows != null) {
      appendRows(example, Arrays.asList(rows));
    }
  }

  /** Appends the rows to the example as indented lines, one line per row. */
  private static void appendRows(StringBuilder example, List<StackTraceRow> rows) {
    for (StackTraceRow row : rows) {
      if (row != null) {
        example.append("    ").append(row).append('\n');
      }
    }
  }

  /**
   * Adds the exception's {@code "class: message"} header line to a stack trace example, after a
   * blank line if the example already has content. An exception with neither class nor message has
   * no header.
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

  private static String simpleClassName(ExceptionDescription ex) {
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

  /** Builds the span row of the first event of a span. */
  private static SpanRow newSpanRow(LogEventData dto) {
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
    ret.setTenantId(dto.getTenantId());
    ret.setHasException(isHasException(dto));
    ret.setNoTraceId(isNoTraceId(dto));
    return ret;
  }

  /** Builds the row which records that the exception of the event occurred in its span. */
  private static ExceptionInstanceRow newExceptionInstanceRow(
      LogEventData event, long exceptionId) {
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

  private static boolean isHasException(LogEventData dto) {
    return dto.getExceptionsChain() != null && dto.getExceptionsChain().length > 0;
  }

  private static boolean isNoTraceId(LogEventData dto) {
    return dto.getAction() != null && dto.getAction().startsWith(Actions.NO_TRACE_ID_PREFIX);
  }

  /**
   * Refreshes the span row with what the event adds to it.
   *
   * @return {@code true} when the event changed the row, so that it has to be written later
   */
  private static boolean refreshSpan(SpanRow row, LogEventData dto) {
    return propagateFieldsIfNeeded(dto, row);
  }

  private static boolean propagateFieldsIfNeeded(LogEventData from, SpanRow to) {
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

  /**
   * Holds the per-shard persistence state.
   *
   * <p>Each shard owns the synchronization root and the deferred-maintenance machinery previously
   * shared by all events, so hot traces serialize only against traces mapping to the same shard.
   */
  private final class Shard {
    private final Object syncRoot = new Object();

    /**
     * Delays the persist of span updates to improve performance, so the DB row is not persisted on
     * each log line. Delayed updates may be lost on node crash, which is acceptable because logs
     * are not considered that valuable and a node crash is quite unlikely. The updates which are
     * due at the same time are written with one statement batch.
     */
    private final KeyedDebouncingCaller<String, SpanRow> postponedPersist =
        new KeyedDebouncingCaller<>(
            LogsPersistServiceImpl.this::persistAll,
            LogsPersistServiceImpl.this::persist,
            MAX_AGE,
            MAINTENANCE_INTERVAL);

    /**
     * Flushes expired {@link #postponedPersist} items when this shard stops receiving events. While
     * events arrive, {@link #flushDeferredUpdatesIfDue()} flushes them and keeps postponing this
     * trigger, so it only fires after {@link #MAX_AGE} of inactivity.
     */
    private final IdleTrigger postponedPersistTrigger;

    /**
     * Defers the exception hash row lastSeenAt refresh so a burst of the same exception costs one
     * UPDATE per MAX_AGE window instead of one per event.
     */
    private final KeyedDebouncingCaller<String, Long> postponedExceptionLastSeen =
        new KeyedDebouncingCaller<>(
            LogsPersistServiceImpl.this::updateExceptionLastSeen, MAX_AGE, MAINTENANCE_INTERVAL);

    /**
     * Behaves like {@link #postponedPersistTrigger}, but flushes expired {@link
     * #postponedExceptionLastSeen} items.
     */
    private final IdleTrigger postponedExceptionLastSeenTrigger;

    private final Cache<String, SpanRow> spansCache =
        CacheBuilder.newBuilder().expireAfterWrite(MAX_AGE).build();

    /**
     * Returns the row of the span which the shard holds in memory, or {@code null} when it holds
     * none, so that the row has to be read from the database. The cache forgets a row {@link
     * #MAX_AGE} after it was put there, which can be earlier than the write of the refresh which
     * was postponed for it, so such a row is taken from {@link #postponedPersist} instead of being
     * read stale from the database, and it is put back into the cache.
     */
    private SpanRow findKnownSpanRow(String spanId) {
      SpanRow ret = spansCache.getIfPresent(spanId);
      if (ret == null) {
        ret = postponedPersist.findPendingSubject(spanId);
        if (ret != null) {
          spansCache.put(spanId, ret);
        }
      }
      return ret;
    }

    private Shard(int index) {
      String threadName = PersistThreads.NAME_PREFIX + "shard-" + index;
      postponedPersistTrigger =
          new IdleTrigger(
              threadName + "-span",
              postponedPersist::flushExpired,
              syncRoot,
              MAX_AGE,
              MAINTENANCE_INTERVAL);
      postponedExceptionLastSeenTrigger =
          new IdleTrigger(
              threadName + "-exception",
              postponedExceptionLastSeen::flushExpired,
              syncRoot,
              MAX_AGE,
              MAINTENANCE_INTERVAL);
    }

    /** Runs due deferred maintenance; must be called while holding {@link #syncRoot}. */
    private void flushDeferredUpdatesIfDue() {
      postponedPersist.flushIfDue();
      postponedPersistTrigger.postpone();
      postponedExceptionLastSeen.flushIfDue();
      postponedExceptionLastSeenTrigger.postpone();
    }
  }

  /**
   * Persists the events which one call handed over for one shard, see {@link
   * LogsPersistServiceImpl}.
   */
  private final class ShardBatch {
    private final Shard shard;
    private final List<BatchEvent> events = new ArrayList<>();

    /**
     * Holds the span rows which the batch builds for the spans which have no row yet; {@link
     * #storeSpanRows()} writes them.
     */
    private final List<SpanRow> newSpanRows = new ArrayList<>();

    private ShardBatch(Shard shard, List<LogEventData> logEvents) {
      this.shard = Preconditions.checkNotNull(shard, "shard must not be null");
      Preconditions.checkArgument(!logEvents.isEmpty(), "logEvents must not be empty");
      for (LogEventData logEvent : logEvents) {
        trimLongtextFieldsIfNeeded(logEvent);
        events.add(new BatchEvent(logEvent));
      }
    }

    /**
     * Persists the batch for {@link LogsPersistServiceImpl#persistAll(Collection)}: every event
     * which is not persisted is logged with the reason, and the other events stay persisted.
     */
    private void persistEventsIndependently() {
      Exception stoppingException = persistEvents();
      for (BatchEvent event : events) {
        if (!event.isStored()) {
          log.warn(
              "Persist failed for trace {}",
              event.logEvent.getTraceId(),
              event.failureOf(stoppingException));
        }
      }
    }

    /**
     * Persists the batch for {@link LogsPersistServiceImpl#persist(LogEventData)}: the failure of
     * the event reaches the caller.
     */
    private void persistEventsOrThrow() {
      Exception stoppingException = persistEvents();
      for (BatchEvent event : events) {
        if (!event.isStored()) {
          throw event.failureOf(stoppingException);
        }
      }
    }

    /**
     * Persists the events in three steps: the exception instances are written first, then the span
     * rows, then the log lines. The first exception which stops a step is returned instead of being
     * thrown, and the events which the step did not reach count as failed by it. The events whose
     * lines the steps stored are reported to the listener whichever exception stopped the steps.
     */
    private Exception persistEvents() {
      Exception stoppingException;
      try {
        storeExceptionInstances();
        storeSpanRows();
        storeLogLines();
        stoppingException = null;
      } catch (RuntimeException e) {
        stoppingException = e;
      }
      reportStoredEvents();
      return stoppingException;
    }

    /** Reports the events whose lines the batch stored to {@link #logsPersistListener}. */
    private void reportStoredEvents() {
      List<PersistedEvent> storedEvents = new ArrayList<>(events.size());
      for (BatchEvent event : events) {
        if (event.isStored()) {
          PersistedEvent storedEvent = new PersistedEvent();
          storedEvent.setEvent(event.logEvent);
          storedEvent.setExceptionId(event.exceptionId);
          storedEvents.add(storedEvent);
        }
      }
      if (!storedEvents.isEmpty()) {
        logsPersistListener.eventsStored(storedEvents);
      }
    }

    /**
     * Stores the exception instances of the batch: the hashes which neither the cache nor the
     * database knows are registered, the instance rows are written with one batch, and the refresh
     * of the last seen time of the hashes is postponed. An event whose hash cannot be built or
     * registered fails alone, exactly like an event whose row cannot be inserted.
     */
    private void storeExceptionInstances() {
      Map<String, ExceptionHashRow> hashRowsByHash = findExceptionHashRows();
      List<ExceptionInstanceRow> instanceRows = new ArrayList<>();
      List<BatchEvent> exceptionEvents = new ArrayList<>();
      for (BatchEvent event : events) {
        if (!event.isPending() || event.exceptionHash == null) {
          continue;
        }
        shard.postponedExceptionLastSeen.postpone(
            event.exceptionHash, event.logEvent.getTimeStamp());
        Long exceptionId = hashRowsByHash.get(event.exceptionHash).getId();
        event.exceptionId = exceptionId;
        instanceRows.add(newExceptionInstanceRow(event.logEvent, exceptionId));
        exceptionEvents.add(event);
      }
      insertExceptionInstances(instanceRows, exceptionEvents);
    }

    /**
     * Finds the rows of the exception hashes of the pending events: a hash which the cache does not
     * know is looked up with one query for the whole batch, and a hash which has no row yet is
     * registered. An event with an exception which can be neither hashed nor registered fails here.
     * Every pending event with an exception which is still pending knows its hash row afterwards.
     */
    private Map<String, ExceptionHashRow> findExceptionHashRows() {
      Map<String, ExceptionHashRow> builtRowsByHash = new LinkedHashMap<>();
      for (BatchEvent event : events) {
        if (!event.isPending()) {
          continue;
        }
        ExceptionHashRow builtRow = buildExceptionHashRowOf(event);
        if (builtRow == null) {
          continue;
        }
        event.exceptionHash = builtRow.getExceptionHash();
        builtRowsByHash.putIfAbsent(builtRow.getExceptionHash(), builtRow);
      }
      Map<String, ExceptionHashRow> ret = new HashMap<>();
      List<String> unknownHashes = new ArrayList<>();
      for (String exceptionHash : builtRowsByHash.keySet()) {
        ExceptionHashRow cachedRow = exceptionHashRowCache.getIfPresent(exceptionHash);
        if (cachedRow == null) {
          unknownHashes.add(exceptionHash);
        } else {
          ret.put(exceptionHash, cachedRow);
        }
      }
      registerExceptionHashRows(unknownHashes, builtRowsByHash, ret);
      return ret;
    }

    /**
     * Builds the exception hash row of the event. An exception while it is built fails the event,
     * so that the other events of the batch are persisted.
     */
    private ExceptionHashRow buildExceptionHashRowOf(BatchEvent event) {
      try {
        return buildExceptionHashRow(event.logEvent);
      } catch (RuntimeException e) {
        event.fail(e);
        return null;
      }
    }

    /**
     * Looks up the hashes the cache does not know with one query and registers those without a row.
     * A hash which cannot be registered fails the events of the batch which carry it.
     */
    private void registerExceptionHashRows(
        List<String> unknownHashes,
        Map<String, ExceptionHashRow> builtRowsByHash,
        Map<String, ExceptionHashRow> hashRowsByHash) {
      if (unknownHashes.isEmpty()) {
        return;
      }
      for (ExceptionHashRow existingRow :
          exceptionHashRowService.findByExceptionHashes(unknownHashes)) {
        exceptionHashRowCache.put(existingRow.getExceptionHash(), existingRow);
        hashRowsByHash.put(existingRow.getExceptionHash(), existingRow);
      }
      Map<String, Exception> registrationFailuresByHash = new HashMap<>();
      for (String exceptionHash : unknownHashes) {
        if (hashRowsByHash.containsKey(exceptionHash)) {
          continue;
        }
        try {
          ExceptionHashRow createdRow =
              createOrAdoptExistingRow(exceptionHash, builtRowsByHash.get(exceptionHash));
          exceptionHashRowCache.put(exceptionHash, createdRow);
          hashRowsByHash.put(exceptionHash, createdRow);
        } catch (RuntimeException e) {
          registrationFailuresByHash.put(exceptionHash, e);
        }
      }
      for (BatchEvent event : events) {
        if (event.isPending() && registrationFailuresByHash.containsKey(event.exceptionHash)) {
          event.fail(registrationFailuresByHash.get(event.exceptionHash));
        }
      }
    }

    /**
     * Inserts the exception instance rows with one batch, each for its event. A batch which fails
     * is inserted row by row, so that only the events whose row cannot be inserted fail.
     */
    private void insertExceptionInstances(
        List<ExceptionInstanceRow> instanceRows, List<BatchEvent> owners) {
      if (instanceRows.isEmpty()) {
        return;
      }
      try {
        exceptionInstanceRowDao.insertAll(instanceRows);
        return;
      } catch (Exception e) {
        log.warn(
            "Inserting {} exception instances in one batch failed, inserting them one by one",
            instanceRows.size(),
            e);
      }
      for (int i = 0; i < instanceRows.size(); i++) {
        try {
          exceptionInstanceRowService.create(instanceRows.get(i));
        } catch (Exception e) {
          owners.get(i).fail(e);
        }
      }
    }

    /**
     * Stores the span rows of the batch: the spans which the shard holds no row for are looked up
     * with one query, a span which has no row yet gets one built from its first event, and the
     * built rows are written with one batch. Every pending event which is still pending knows its
     * span row afterwards, and an event whose span row was not written has failed.
     */
    private void storeSpanRows() {
      Map<String, BatchEvent> firstEventsBySpanId = firstEventsOfUnknownSpans();
      Map<String, SpanRow> spanRowsById = findSpanRows(firstEventsBySpanId);
      Map<String, Exception> failuresBySpanId = insertSpanRows();
      spanRowsById.keySet().removeAll(failuresBySpanId.keySet());
      for (SpanRow newSpanRow : newSpanRows) {
        if (!failuresBySpanId.containsKey(newSpanRow.getId())) {
          shard.spansCache.put(newSpanRow.getId(), newSpanRow);
        }
      }
      assignSpanRows(firstEventsBySpanId, spanRowsById, failuresBySpanId);
    }

    /**
     * Finds the first pending event of every span of the batch which the shard does not hold a row
     * for. An event whose span the shard holds a row for gets that row right away.
     */
    private Map<String, BatchEvent> firstEventsOfUnknownSpans() {
      Map<String, BatchEvent> ret = new LinkedHashMap<>();
      for (BatchEvent event : events) {
        if (!event.isPending()) {
          continue;
        }
        String spanId = event.logEvent.getSpanId();
        SpanRow knownRow = shard.findKnownSpanRow(spanId);
        if (knownRow == null) {
          ret.putIfAbsent(spanId, event);
        } else {
          event.spanRow = knownRow;
        }
      }
      return ret;
    }

    /**
     * Looks up the spans of the given events with one query and builds a row for every span which
     * has none yet; the built rows are collected in {@link #newSpanRows} and written afterwards.
     * The rows found in the database are put into the cache of the shard.
     *
     * @return the span rows of the batch by span id
     */
    private Map<String, SpanRow> findSpanRows(Map<String, BatchEvent> firstEventsBySpanId) {
      Map<String, SpanRow> ret = new HashMap<>();
      if (firstEventsBySpanId.isEmpty()) {
        return ret;
      }
      for (SpanRow existingRow : spanRowService.findBySpanIds(firstEventsBySpanId.keySet())) {
        shard.spansCache.put(existingRow.getId(), existingRow);
        ret.put(existingRow.getId(), existingRow);
      }
      for (Map.Entry<String, BatchEvent> entry : firstEventsBySpanId.entrySet()) {
        if (!ret.containsKey(entry.getKey())) {
          SpanRow newSpanRow = newSpanRow(entry.getValue().logEvent);
          newSpanRows.add(newSpanRow);
          ret.put(entry.getKey(), newSpanRow);
        }
      }
      return ret;
    }

    /**
     * Inserts the new span rows with one batch and reports each row which was created.
     *
     * @return by span id, why a row could not be created. A batch which fails is inserted row by
     *     row, so that only the spans whose row cannot be written fail.
     */
    private Map<String, Exception> insertSpanRows() {
      if (newSpanRows.isEmpty()) {
        return Map.of();
      }
      Map<String, Exception> ret = new HashMap<>();
      List<SpanRow> createdRows = new ArrayList<>(newSpanRows);
      try {
        spanRowDao.createAll(newSpanRows);
      } catch (Exception e) {
        log.warn(
            "Inserting {} span rows in one batch failed, inserting them one by one",
            newSpanRows.size(),
            e);
        createdRows.clear();
        for (SpanRow newSpanRow : newSpanRows) {
          try {
            spanRowService.create(newSpanRow);
            createdRows.add(newSpanRow);
          } catch (Exception createException) {
            ret.put(
                newSpanRow.getId(),
                new RuntimeException(
                    "Failed to create new span " + newSpanRow.getId(), createException));
          }
        }
      }
      // Reported outside the handling of a failed write: a listener which throws must not make the
      // rows look unwritten
      logsPersistListener.spanRowsWritten(createdRows);
      return ret;
    }

    /**
     * Hands its span row to every pending event whose span was looked up or built by the batch; an
     * event whose span row was not written fails. The events whose span the shard already held a
     * row for keep the row which {@link #firstEventsOfUnknownSpans()} handed them.
     */
    private void assignSpanRows(
        Map<String, BatchEvent> firstEventsBySpanId,
        Map<String, SpanRow> spanRowsById,
        Map<String, Exception> failuresBySpanId) {
      for (BatchEvent event : events) {
        if (!event.isPending() || !firstEventsBySpanId.containsKey(event.logEvent.getSpanId())) {
          continue;
        }
        String spanId = event.logEvent.getSpanId();
        event.spanRow = spanRowsById.get(spanId);
        if (event.spanRow == null) {
          event.fail(failuresBySpanId.get(spanId));
        }
      }
    }

    /** Stores the log line of every pending event. */
    private void storeLogLines() {
      for (BatchEvent event : events) {
        if (event.isPending()) {
          storeLogLine(event);
        }
      }
    }

    /**
     * Refreshes the span row with what the event adds to it, stores the line, and postpones the
     * write of the row when the event changed it. An event whose line cannot be stored fails, and
     * its span row leaves the cache, so that the next event of the span takes the row of a write
     * which is still postponed, or reads the row from the database again when none is.
     */
    private void storeLogLine(BatchEvent event) {
      try {
        boolean isSpanRowChanged = refreshSpan(event.spanRow, event.logEvent);
        logLinesIoService.persistLogEvent(event.logEvent);
        if (isSpanRowChanged) {
          shard.postponedPersist.postpone(event.spanRow.getId(), event.spanRow);
        }
        event.isStored = true;
      } catch (Exception e) {
        shard.spansCache.invalidate(event.spanRow.getId());
        event.fail(e);
      }
    }
  }

  /** One event of a batch with what was persisted for it so far. */
  private static final class BatchEvent {
    private final LogEventData logEvent;

    /** Holds the hash of the exception of the event, or {@code null} while it is not known. */
    private String exceptionHash;

    /** Holds the id of the row of the exception hash of the event; {@code null} without one. */
    private Long exceptionId;

    /** Holds the span row of the event once the span rows of the batch are stored. */
    private SpanRow spanRow;

    /** Holds why the event is not persisted any further, or {@code null} while it is. */
    private Exception failure;

    /** Tells whether the log line of the event is stored. */
    private boolean isStored;

    private BatchEvent(LogEventData logEvent) {
      this.logEvent = Preconditions.checkNotNull(logEvent, "logEvent must not be null");
    }

    /**
     * Tells whether the event is neither stored nor failed, so that the steps of the batch persist
     * it.
     */
    private boolean isPending() {
      return !isStored && failure == null;
    }

    /** Tells whether the log line of the event is stored. */
    private boolean isStored() {
      return isStored;
    }

    /** Makes the steps of the batch skip the event from now on. */
    private void fail(Exception cause) {
      failure = Preconditions.checkNotNull(cause, "cause must not be null");
    }

    /**
     * Returns why the event is not stored, as the failure of the event: its own failure, or the one
     * which stopped its batch.
     */
    private RuntimeException failureOf(Exception stoppingException) {
      Exception cause = failure != null ? failure : stoppingException;
      return new RuntimeException("Persisting of the event failed", cause);
    }
  }
}
