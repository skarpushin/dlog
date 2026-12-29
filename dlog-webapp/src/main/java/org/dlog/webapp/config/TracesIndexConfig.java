package org.dlog.webapp.config;

import jakarta.servlet.ServletContext;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.dlog.webapp.db.SpanRowService;
import org.dlog.webapp.logs_persister.LogLinesIoService;
import org.dlog.webapp.traces_index.IndexFragmentsRenderer;
import org.dlog.webapp.traces_index.LogSearchProgressRegistry;
import org.dlog.webapp.traces_index.TracesIndexService;
import org.dlog.webapp.traces_index.impl.IndexFragmentsRendererImpl;
import org.dlog.webapp.traces_index.impl.LogSearchProgressRegistryImpl;
import org.dlog.webapp.traces_index.impl.TracesIndexServiceImpl;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.thymeleaf.spring6.SpringTemplateEngine;

/**
 * Provides the content of the traces index pages and the streams of the log-contents searches which
 * the pages watch.
 */
@Configuration
public class TracesIndexConfig {

  /**
   * Holds the beginning of the names of the threads which run the watched log-contents searches.
   */
  static final String SEARCH_THREAD_NAME_PREFIX = "dlog-search-";

  @Bean
  TracesIndexService tracesIndexService(
      SpanRowService spanRowService, LogLinesIoService logLinesIoService) {
    return new TracesIndexServiceImpl(spanRowService, logLinesIoService);
  }

  @Bean
  IndexFragmentsRenderer indexFragmentsRenderer(
      SpringTemplateEngine templateEngine,
      ServletContext servletContext,
      ApplicationContext applicationContext) {
    return new IndexFragmentsRendererImpl(templateEngine, servletContext, applicationContext);
  }

  @Bean
  LogSearchProgressRegistry logSearchProgressRegistry(
      TracesIndexService tracesIndexService,
      IndexFragmentsRenderer indexFragmentsRenderer,
      ExecutorService logSearchExecutor) {
    return new LogSearchProgressRegistryImpl(
        tracesIndexService, indexFragmentsRenderer, logSearchExecutor, System::currentTimeMillis);
  }

  /** Runs the log-contents searches which pages watch, on one thread per running search. */
  @Bean(destroyMethod = "shutdown")
  ExecutorService logSearchExecutor() {
    AtomicInteger threadNumbers = new AtomicInteger();
    return Executors.newCachedThreadPool(
        runnable -> {
          Thread thread =
              new Thread(runnable, SEARCH_THREAD_NAME_PREFIX + threadNumbers.incrementAndGet());
          thread.setDaemon(true);
          return thread;
        });
  }
}
