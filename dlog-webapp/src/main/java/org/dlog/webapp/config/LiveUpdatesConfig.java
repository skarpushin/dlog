package org.dlog.webapp.config;

import com.google.gson.Gson;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.atomic.AtomicInteger;
import org.dlog.webapp.db.SpanRowService;
import org.dlog.webapp.db.dao.ExceptionInstanceRowService;
import org.dlog.webapp.live_updates.LiveUpdatesRegistry;
import org.dlog.webapp.live_updates.impl.LiveUpdatesRegistryImpl;
import org.dlog.webapp.logs_persister.LogLinesIoService;
import org.dlog.webapp.logs_persister.TraceEventsEnricher;
import org.dlog.webapp.traces_index.IndexFragmentsRenderer;
import org.dlog.webapp.traces_index.TracesIndexService;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Provides the streams of live updates which the pages of the WebUI watch while the user switched
 * the live updates of a page on.
 */
@Configuration
public class LiveUpdatesConfig {

  /** Holds the beginning of the names of the threads which send the live updates to the pages. */
  static final String UPDATE_THREAD_NAME_PREFIX = "dlog-live-";

  @Bean
  LiveUpdatesRegistry liveUpdatesRegistry(
      TracesIndexService tracesIndexService,
      IndexFragmentsRenderer indexFragmentsRenderer,
      SpanRowService spanRowService,
      ExceptionInstanceRowService exceptionInstanceRowService,
      LogLinesIoService logLinesIoService,
      TraceEventsEnricher traceEventsEnricher,
      Gson gson,
      ScheduledExecutorService liveUpdatesExecutor) {
    return new LiveUpdatesRegistryImpl(
        tracesIndexService,
        indexFragmentsRenderer,
        spanRowService,
        exceptionInstanceRowService,
        logLinesIoService,
        traceEventsEnricher,
        gson,
        liveUpdatesExecutor);
  }

  /**
   * Sends the live updates to the pages, at most one update per page at a time. A page which
   * searches the log contents of an arriving trace takes longer, which must not hold up the other
   * pages.
   */
  @Bean(destroyMethod = "shutdown")
  ScheduledExecutorService liveUpdatesExecutor() {
    AtomicInteger threadNumbers = new AtomicInteger();
    return Executors.newScheduledThreadPool(
        4,
        runnable -> {
          Thread thread =
              new Thread(runnable, UPDATE_THREAD_NAME_PREFIX + threadNumbers.incrementAndGet());
          thread.setDaemon(true);
          return thread;
        });
  }
}
