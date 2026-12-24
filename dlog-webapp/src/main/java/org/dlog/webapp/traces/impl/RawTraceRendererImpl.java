package org.dlog.webapp.traces.impl;

import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.Stack;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import org.dlog.shared.dto.ExceptionDescription;
import org.dlog.shared.dto.LogEventData;
import org.dlog.shared.dto.StackTraceRow;
import org.dlog.webapp.db.SpanRowService;
import org.dlog.webapp.db.rows.SpanRow;
import org.dlog.webapp.logs_persister.LogLinesIoService;
import org.dlog.webapp.traces.RawTraceRenderer;
import org.dlog.webapp.traces.RawTraceText;
import org.dlog.webapp.utils.TimestampFormat;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.util.StringUtils;
import org.summerb.easycrud.query.OrderBy;
import org.summerb.easycrud.tools.EasyCrudDtoUtils;

/**
 * Writes traces as plain text through the row service of the spans and the log file storage. A span
 * which has no row of its own is written through its child spans, which know its trace.
 */
public class RawTraceRendererImpl implements RawTraceRenderer {
  private static final Logger log = LoggerFactory.getLogger(RawTraceRendererImpl.class);

  private final SpanRowService spanRowService;
  private final LogLinesIoService logLinesIoService;
  private final OrderBy orderByStartedAt;

  public RawTraceRendererImpl(SpanRowService spanRowService, LogLinesIoService logLinesIoService) {
    this.spanRowService = spanRowService;
    this.logLinesIoService = logLinesIoService;
    this.orderByStartedAt = spanRowService.orderBy(SpanRow::getStartedAt).asc();
  }

  @Override
  public void renderTrace(String traceId, RawTraceText out, ZoneId tz) {
    List<SpanRow> spans =
        spanRowService.query().eq(SpanRow::getTraceId, traceId).findAll(orderByStartedAt);
    for (SpanRow spanRow : spans) {
      printSpanHeader(spanRow, out, tz);
    }
    printLogLines(traceId, event -> true, out, tz);
  }

  @Override
  public void renderSpan(String spanId, boolean recursive, RawTraceText out, ZoneId tz) {
    List<SpanRow> spans = findThisAndChildSpans(spanId);
    String traceId = spans.stream().map(SpanRow::getTraceId).findFirst().orElse(null);
    if (traceId == null) {
      out.printf("Couldn't identify Trace ID for Span ID %s", spanId);
      return;
    }

    printSpanHeaders(spans, spanId, recursive, out, tz);
    Set<String> spanIds = spans.stream().map(SpanRow::getId).collect(Collectors.toSet());
    Predicate<LogEventData> included =
        recursive
            ? event -> spanIds.contains(event.getSpanId())
            : event -> spanId.equals(event.getSpanId());
    printLogLines(traceId, included, out, tz);
  }

  /** Prints the headers of the spans which are written: this span only, or it and its children. */
  private static void printSpanHeaders(
      List<SpanRow> spans, String spanId, boolean recursive, RawTraceText out, ZoneId tz) {
    // The traversal which collected the spans is depth-first, so sort them chronologically
    spans.sort(Comparator.comparingLong(SpanRow::getStartedAt));
    for (SpanRow spanRow : spans) {
      if (recursive || spanId.equals(spanRow.getId())) {
        printSpanHeader(spanRow, out, tz);
      }
    }
  }

  /** Prints a header describing the given SpanRow before its log lines. */
  private static void printSpanHeader(SpanRow spanRow, RawTraceText out, ZoneId tz) {
    if (Objects.equals(spanRow.getId(), spanRow.getTraceId())) {
      out.println("Trace ID: " + spanRow.getTraceId());
    } else if (StringUtils.hasText(spanRow.getParentSpanId())
        && Objects.equals(spanRow.getTraceId(), spanRow.getParentSpanId())) {
      // Child the 1st level child
      out.println("Child Span ID: " + spanRow.getId());
    } else {
      out.println("Span ID: " + spanRow.getId() + ", Child of: " + spanRow.getParentSpanId());
    }

    out.println("  action:          " + spanRow.getAction());
    out.println(
        "  user ID:         "
            + (spanRow.getUserId() == null ? "<not specified>" : spanRow.getUserId()));
    out.println("  user IP:         " + spanRow.getIp());
    out.println(
        "  tenant ID:       "
            + (spanRow.getTenantId() == null ? "<not specified>" : spanRow.getTenantId()));
    out.println("  Started At:      " + TimestampFormat.format(spanRow.getStartedAt(), tz));
    out.println(
        "  Finished At:     "
            + TimestampFormat.format(spanRow.getFinishedAt(), tz)
            + " ("
            + formatDuration(spanRow.getFinishedAt() - spanRow.getStartedAt())
            + ")");

    out.println("  node IP / Name:  " + spanRow.getNodeIp() + " / " + spanRow.getNodeName());
    out.println("  Service:         " + spanRow.getServiceName());
    out.println("  Service version: " + spanRow.getServiceVersion());

    out.println();
  }

  /** Formats the given duration in a human readable form, e.g. "1h 2m 3s 456ms". */
  private static String formatDuration(long durationMillis) {
    long millis = durationMillis % 1000;
    long seconds = durationMillis / 1000 % 60;
    long minutes = durationMillis / 60_000 % 60;
    long hours = durationMillis / 3_600_000;
    StringBuilder ret = new StringBuilder();
    if (hours > 0) {
      ret.append(hours).append("h ");
    }
    if (minutes > 0) {
      ret.append(minutes).append("m ");
    }
    if (seconds > 0) {
      ret.append(seconds).append("s ");
    }
    if (millis > 0) {
      ret.append(millis).append("ms");
    }
    if (ret.isEmpty()) {
      return "0ms";
    }
    return ret.toString().trim();
  }

  /** Writes every log line of the trace which the given filter accepts. */
  private void printLogLines(
      String traceId, Predicate<LogEventData> included, RawTraceText out, ZoneId tz) {
    Long bucketMillis = spanRowService.findTraceBucket(traceId);
    if (bucketMillis == null) {
      return;
    }
    logLinesIoService.pump(
        traceId,
        bucketMillis,
        event -> {
          if (included.test(event)) {
            printLogLine(event, out, tz);
          }
          return true;
        });
  }

  private void printLogLine(LogEventData event, RawTraceText os, ZoneId tz) {
    try {
      os.print(TimestampFormat.format(event.getTimeStamp(), tz));
      os.print("  ");
      padRight(5, event.getSeverity(), os);
      os.print("  ");
      os.print(event.getSpanId());
      os.print("  ");
      os.print(event.getServiceName());
      os.print("  ");
      os.print(getShortLoggerName(event));
      os.print("  ");
      os.print(event.getMessage());
      os.println();

      printExceptions(event, os);

    } catch (Exception e) {
      log.warn("Failed to print a log line of trace {}", event.getTraceId(), e);
    }
  }

  /** Prints the exceptions chain of the event, each exception followed by an empty line. */
  private static void printExceptions(LogEventData event, RawTraceText os) {
    if (event.getExceptionsChain() == null) {
      return;
    }
    for (ExceptionDescription exception : event.getExceptionsChain()) {
      printException(exception, os);
    }
    os.println();
  }

  /** Prints the exception with its message and its stack trace rows, indented. */
  private static void printException(ExceptionDescription exception, RawTraceText os) {
    os.print(exception.getExceptionClass());
    os.print(": ");
    os.println(exception.getMessage());
    for (StackTraceRow stRow : exception.getStackTrace()) {
      os.print("    ");
      os.print(stRow.toString());
      os.println();
    }
  }

  private static void padRight(int count, String severity, RawTraceText os) {
    if (severity == null) {
      printSpaces(count, os);
    } else if (severity.length() >= count) {
      os.print(severity);
    } else {
      printSpaces(count - severity.length(), os);
      os.print(severity);
    }
  }

  private static void printSpaces(int count, RawTraceText os) {
    for (int i = 0; i < count; i++) {
      os.print(" ");
    }
  }

  private static String getShortLoggerName(LogEventData event) {
    String ret = event.getLoggerName();
    if (!ret.contains(".")) {
      return ret;
    }
    int dotPos = ret.lastIndexOf('.');
    return ret.substring(dotPos + 1);
  }

  /** Finds the span and, through it, all spans of its trace down from it. */
  private List<SpanRow> findThisAndChildSpans(String spanId) {
    SpanRow spanRow = spanRowService.findById(spanId);
    if (spanRow != null) {
      return collectThisAndChildSpans(spanRow);
    }
    return resolveChildrenUsingParentIdOnly(spanId);
  }

  /**
   * Finds the child spans for the case when there is no SpanRow for the given span id, but other
   * spans refer to it as their parent.
   */
  private List<SpanRow> resolveChildrenUsingParentIdOnly(String spanId) {
    List<SpanRow> directChildren =
        spanRowService.query().eq(SpanRow::getParentSpanId, spanId).findAll(orderByStartedAt);
    if (directChildren.isEmpty()) {
      return Collections.emptyList();
    }

    String traceId =
        directChildren.stream()
            .map(SpanRow::getTraceId)
            .findFirst()
            .orElseThrow(
                () -> new IllegalStateException("traceId must not be null in found spans"));

    List<SpanRow> all =
        spanRowService
            .query()
            .eq(SpanRow::getTraceId, traceId)
            .notIn(SpanRow::getId, EasyCrudDtoUtils.enumerateIds(directChildren))
            .findAll(orderByStartedAt);
    if (all.isEmpty()) {
      return directChildren;
    }

    List<SpanRow> ret = new ArrayList<>(directChildren);
    Stack<SpanRow> stack = new Stack<>();
    directChildren.forEach(stack::push);
    resolveChildren(stack, all, ret);

    return ret;
  }

  private List<SpanRow> collectThisAndChildSpans(SpanRow spanRow) {
    List<SpanRow> ret = new ArrayList<>();
    ret.add(spanRow);

    List<SpanRow> all =
        spanRowService
            .query()
            .eq(SpanRow::getTraceId, spanRow.getTraceId())
            .ne(SpanRow::getId, spanRow.getId())
            .findAll(orderByStartedAt);

    if (all.isEmpty()) {
      return ret;
    }

    Stack<SpanRow> stack = new Stack<>();
    stack.push(spanRow);
    resolveChildren(stack, all, ret);

    return ret;
  }

  /** Collects, depth first, the descendants of the span on the top of the stack. */
  private static void resolveChildren(Stack<SpanRow> stack, List<SpanRow> all, List<SpanRow> ret) {
    while (!stack.isEmpty()) {
      SpanRow cur = stack.pop();
      List<SpanRow> children =
          all.stream()
              .filter(x -> cur.getId().equals(x.getParentSpanId()))
              .collect(Collectors.toList());
      children.forEach(stack::push);
      ret.addAll(children);
    }
  }
}
