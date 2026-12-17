package org.dlog.webapp.logs_persister.impl;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;
import org.dlog.shared.dto.ExceptionDescription;
import org.dlog.shared.dto.LogEventData;
import org.dlog.webapp.logs_persister.ExceptionHashCalculator;
import org.dlog.webapp.logs_persister.OwnCodePackages;
import org.dlog.webapp.logs_persister.TraceEventException;
import org.dlog.webapp.logs_persister.TraceEventsEnricher;

/**
 * Default {@link TraceEventsEnricher}: an event that has exceptions is deserialized, its exceptions
 * replaced by {@link TraceEventException}s and the event serialized anew.
 *
 * <p>Events without exceptions are told by the presence of their exceptions field alone, without
 * deserializing them - the bulk of the lines of a large trace. A line that turns out unreadable is
 * served as it is, exactly like the stored-events endpoint does.
 */
public class TraceEventsEnricherImpl implements TraceEventsEnricher {
  /**
   * The field of a stored event that carries its exceptions. The server serializes events itself,
   * so an event with exceptions always contains it.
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
      return storedEventJson;
    }
    if (event == null || event.getExceptionsChain() == null) {
      return storedEventJson;
    }
    ExceptionDescription[] stored = event.getExceptionsChain();
    TraceEventException[] served = new TraceEventException[stored.length];
    for (int i = 0; i < stored.length; i++) {
      served[i] =
          TraceEventException.served(
              stored[i],
              exceptionHashCalculator.findOwnCodeFrames(stored[i], ownCodePackages.get()));
    }
    event.setExceptionsChain(served);
    return gson.toJson(event);
  }
}
