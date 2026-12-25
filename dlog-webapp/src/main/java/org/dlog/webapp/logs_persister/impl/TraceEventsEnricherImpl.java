package org.dlog.webapp.logs_persister.impl;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;
import java.util.List;
import org.dlog.shared.dto.ExceptionDescription;
import org.dlog.shared.dto.LogEventData;
import org.dlog.shared.dto.StackTraceRow;
import org.dlog.webapp.logs_persister.ExceptionHashCalculator;
import org.dlog.webapp.logs_persister.OwnCodePackages;
import org.dlog.webapp.logs_persister.TraceEventExceptionDto;
import org.dlog.webapp.logs_persister.TraceEventsEnricher;
import org.dlog.webapp.traces.StackTraceFormat;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Default {@link TraceEventsEnricher} which deserializes an event that has exceptions, replaces its
 * exceptions with {@link TraceEventExceptionDto}s and serializes the event anew.
 *
 * <p>Events without exceptions are detected by the presence of their exceptions field alone,
 * without deserialization, which matters because those lines are the bulk of a large trace. A line
 * that turns out unreadable is served as it is, exactly like the stored-events endpoint does.
 */
public class TraceEventsEnricherImpl implements TraceEventsEnricher {
  private static final Logger log = LoggerFactory.getLogger(TraceEventsEnricherImpl.class);

  /**
   * Holds the name of the field of a stored event that carries its exceptions. The server
   * serializes events itself, so an event with exceptions always contains it.
   */
  private static final String EXCEPTIONS_CHAIN_FIELD = "\"exceptionsChain\"";

  private final ExceptionHashCalculator exceptionHashCalculator;
  private final OwnCodePackages ownCodePackages;
  private final Gson gson;

  public TraceEventsEnricherImpl(
      ExceptionHashCalculator exceptionHashCalculator, OwnCodePackages ownCodePackages, Gson gson) {
    this.exceptionHashCalculator = exceptionHashCalculator;
    this.ownCodePackages = ownCodePackages;
    this.gson = gson;
  }

  @Override
  public String enrich(String storedEventJson) {
    if (!storedEventJson.contains(EXCEPTIONS_CHAIN_FIELD)) {
      return storedEventJson;
    }
    LogEventData event;
    try {
      event = gson.fromJson(storedEventJson, LogEventData.class);
    } catch (JsonParseException e) {
      log.debug("Stored event cannot be parsed, serving it as it is: {}", storedEventJson, e);
      return storedEventJson;
    }
    if (event == null || event.getExceptionsChain() == null) {
      return storedEventJson;
    }
    ExceptionDescription[] stored = event.getExceptionsChain();
    TraceEventExceptionDto[] served = new TraceEventExceptionDto[stored.length];
    for (int i = 0; i < stored.length; i++) {
      served[i] = servedException(stored[i], i > 0);
    }
    event.setExceptionsChain(served);
    return gson.toJson(event);
  }

  /**
   * Builds the exception to serve as {@link TraceEventExceptionDto} describes it, with the stack
   * trace filtered down to the own code frames unless the filter leaves nothing out.
   *
   * @param stored the stored exception
   * @param causedBy tells whether the exception is the cause of another exception of the chain
   * @return the exception to serve, {@code null} when {@code stored} is {@code null}
   */
  private TraceEventExceptionDto servedException(ExceptionDescription stored, boolean causedBy) {
    if (stored == null) {
      return null;
    }
    TraceEventExceptionDto served = new TraceEventExceptionDto();
    served.setExceptionClass(stored.getExceptionClass());
    served.setMessage(stored.getMessage());
    served.setTitle(StackTraceFormat.formatTitle(stored, causedBy));
    served.setStackTraceText(StackTraceFormat.formatFrames(stored.getStackTrace()));
    List<StackTraceRow> ownCodeFrames =
        exceptionHashCalculator.findOwnCodeFrames(stored, ownCodePackages.getBasePackages());
    if (!ownCodeFrames.isEmpty() && ownCodeFrames.size() < stored.getStackTrace().length) {
      served.setFilteredStackTraceText(
          StackTraceFormat.formatFrames(ownCodeFrames.toArray(new StackTraceRow[0])));
    }
    return served;
  }
}
