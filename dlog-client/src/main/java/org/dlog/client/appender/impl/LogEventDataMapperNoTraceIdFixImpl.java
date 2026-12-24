package org.dlog.client.appender.impl;

import com.google.common.base.Preconditions;
import com.google.common.cache.CacheBuilder;
import com.google.common.cache.CacheLoader;
import com.google.common.cache.LoadingCache;
import java.time.Duration;
import org.dlog.client.appender.api.LogEventDataAdapter;
import org.dlog.client.appender.api.LogEventDataMapper;
import org.dlog.client.code.api.TraceIdGenerator;
import org.dlog.shared.Actions;
import org.dlog.shared.dto.LogEventData;
import org.springframework.util.StringUtils;

/**
 * Assigns a generated trace ID to events that lack one by mapping thread names to generated IDs.
 * This fallback prevents loss of log lines and must not be relied upon as the primary trace ID
 * source.
 *
 * <p>Caller code wraps its executions in spans, especially asynchronous ones.
 */
public class LogEventDataMapperNoTraceIdFixImpl implements LogEventDataMapper {
  private final LogEventDataMapper actual;
  private final TraceIdGenerator traceIdGenerator;

  private final LoadingCache<String, String> mapTreadNameToGeneratedTraceId;

  public LogEventDataMapperNoTraceIdFixImpl(
      LogEventDataMapper actual, TraceIdGenerator traceIdGenerator) {
    Preconditions.checkArgument(actual != null, "actual required");
    Preconditions.checkArgument(traceIdGenerator != null, "traceIdGenerator required");
    this.traceIdGenerator = traceIdGenerator;
    this.actual = actual;

    mapTreadNameToGeneratedTraceId =
        CacheBuilder.newBuilder().expireAfterAccess(Duration.ofMinutes(1)).build(loader);
  }

  @SuppressWarnings("FieldCanBeLocal")
  private final CacheLoader<String, String> loader =
      new CacheLoader<>() {
        @Override
        public String load(String key) {
          return traceIdGenerator.generate();
        }
      };

  @Override
  public LogEventData map(LogEventDataAdapter logEventDataAdapter) {
    LogEventData ret = actual.map(logEventDataAdapter);
    if (StringUtils.hasText(ret.getTraceId())) {
      return ret;
    }

    String threadName = ret.getThread();
    if (!StringUtils.hasText(threadName)) {
      threadName = "noTraceIdNoThreadName";
    }

    ret.setTraceId(mapTreadNameToGeneratedTraceId.getUnchecked(threadName));
    ret.setSpanId(ret.getTraceId());

    if (!StringUtils.hasText(ret.getAction())) {
      ret.setAction(Actions.NO_TRACE_ID_PREFIX + " " + threadName);
    }

    return ret;
  }
}
