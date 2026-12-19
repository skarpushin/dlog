package org.dlog.e2e.logback;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import java.io.IOException;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.Timer;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.dlog.client.appender.impl.LogEventDataMapperImpl;
import org.dlog.client.appender.impl.MicroserviceExecutionInfoStaticImpl;
import org.dlog.client.appender.logback.DLogAppenderLogback;
import org.dlog.client.appender.logback.LogEventDataAdapterFactoryLogbackImpl;
import org.dlog.client.appender.sender.netty.LogEventSenderNettyImpl;
import org.dlog.client.code.DLogContextHolder;
import org.dlog.client.code.api.LogSpan;
import org.dlog.shared.dto.DLogCredentials;
import org.dlog.shared.dto.LogEventData;
import org.dlog.shared.io.LogEventDataIoGsonImpl;
import org.dlog.shared.netty.DLogCredentialsMapper;
import org.dlog.webapp.DLogWebApp;
import org.dlog.webapp.logs_persister.LogLinesIoService;
import org.dlog.webapp.inbound.via_own_server.DLogNettyServer;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.MariaDBContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

/**
 * End-to-end test of the Logback client variant: logs through a real Logback {@code LoggerContext}
 * with {@link DLogAppenderLogback} attached, sends the events over the real Netty pipeline to a
 * real DLog server, and verifies message, level, MDC context and exception chain land in both the
 * database and the line storage.
 *
 * <p>This module intentionally binds slf4j to Logback only (see the {@code log4j-slf4j2-impl}
 * exclusion in {@code pom.xml}), which is why it cannot live in {@code dlog-e2e}.
 */
@Testcontainers
class DLogClientLogbackE2ETest {
  private static final String DB_PASSWORD = "dlog-e2e-password";
  private static final String INFO_MARKER_PREFIX = "e2e-logged-event-marker-";
  private static final String EXCEPTION_MESSAGE_PREFIX = "e2e-exception-message-";

  @Container
  private static final MariaDBContainer<?> MARIADB =
      new MariaDBContainer<>(DockerImageName.parse("mariadb:11.4.5"))
          .withDatabaseName("dlog")
          .withUsername("dlog")
          .withPassword(DB_PASSWORD);

  @Test
  void logbackClientEventReachesServerStorage() throws Exception {
    int nettyPort = findFreePort();
    Path nettyConfig = createNettyConfig(nettyPort);
    try (RunningDLog app = startApplication(nettyConfig)) {
      String traceId = logClientEvent(nettyPort, app.jdbcTemplate());
      verifyPersistedTrace(app, traceId);
    } finally {
      Files.deleteIfExists(nettyConfig);
    }
  }

  private RunningDLog startApplication(Path nettyConfig) {
    SpringApplicationBuilder builder =
        new SpringApplicationBuilder(DLogWebApp.class)
            .web(WebApplicationType.SERVLET)
            .properties("spring.main.banner-mode=off");
    String[] arguments = {
      "--spring.profiles.active=db-mariadb,login-database",
      "--spring.datasource.url=" + MARIADB.getJdbcUrl(),
      "--spring.datasource.username=" + MARIADB.getUsername(),
      "--spring.datasource.password=" + MARIADB.getPassword(),
      "--server.port=0",
      "--netty.server.config.file-location=" + nettyConfig,
      "--logdata.storage.base-path=target/e2e-logback-log-data"
    };
    ConfigurableApplicationContext context = builder.run(arguments);
    JdbcTemplate jdbcTemplate = context.getBean(JdbcTemplate.class);
    return new RunningDLog(context, jdbcTemplate);
  }

  private String logClientEvent(int nettyPort, JdbcTemplate jdbcTemplate) throws Exception {
    Timer timer = new Timer("dlog-e2e-logback-client", true);
    LogEventSenderNettyImpl sender =
        new LogEventSenderNettyImpl("localhost", nettyPort, new LogEventDataIoGsonImpl(), timer);
    LoggerContext loggerContext = (LoggerContext) LoggerFactory.getILoggerFactory();
    String loggerName = "org.dlog.e2e.logback.client";
    Logger logger = loggerContext.getLogger(loggerName);
    logger.setLevel(Level.INFO);
    logger.setAdditive(false);
    DLogAppenderLogback appender = new DLogAppenderLogback();
    try {
      appender.setContext(loggerContext);
      appender.setName("DLogE2ELogback");
      appender.start();
      logger.addAppender(appender);

      appender.setLogEventDataAdapterFactory(new LogEventDataAdapterFactoryLogbackImpl());
      appender.setLogEventSender(sender);
      appender.setLogEventDataMapper(
          new LogEventDataMapperImpl(
              new MicroserviceExecutionInfoStaticImpl("e2e-service", "1", "127.0.0.1", "e2e")));
      appender.enable();

      sender.connectAsync(DLogCredentialsMapper.map(new DLogCredentials("client", "123")));
      waitFor(() -> sender.isCanSend(), Duration.ofSeconds(15), "The client did not authenticate");

      String traceId;
      try (LogSpan span = DLogContextHolder.rootSpan("logback-verification")) {
        span.setUser("e2e-user");
        traceId = span.getTraceId();
        logger.info(INFO_MARKER_PREFIX + traceId);
        logger.error(
            "e2e-logged-exception-marker-" + traceId,
            new IllegalStateException(EXCEPTION_MESSAGE_PREFIX + traceId));
      }

      waitFor(
          () -> {
            Map<String, Object> row = spansRow(jdbcTemplate, traceId);
            return row != null && Boolean.TRUE.equals(row.get("has_exception"));
          },
          Duration.ofSeconds(15),
          "The server did not persist the Logback trace with its exception");
      waitFor(
          () ->
              jdbcTemplate.queryForObject(
                      "select count(*) from exception_instances where trace_id = ?",
                      Integer.class,
                      traceId)
                  > 0,
          Duration.ofSeconds(15),
          "The server did not persist the exception instance");
      return traceId;
    } finally {
      appender.disable();
      sender.disconnect();
      timer.cancel();
      logger.detachAppender(appender);
      appender.stop();
    }
  }

  private void verifyPersistedTrace(RunningDLog app, String traceId) throws Exception {
    JdbcTemplate jdbcTemplate = app.jdbcTemplate();
    Map<String, Object> spanRow = spansRow(jdbcTemplate, traceId);
    assertEquals("e2e-user", spanRow.get("user_id"), "Span user must come from the Logback MDC");
    assertEquals("e2e-service", spanRow.get("service_name"), "Span service must come from mapper");
    assertEquals(
        "logback-verification",
        spanRow.get("action"),
        "Span action must come from the Logback MDC");
    assertEquals(
        Boolean.TRUE, spanRow.get("has_exception"), "Span must be marked as having an exception");

    String messageChain = messageChainExample(jdbcTemplate, traceId);
    assertTrue(
        messageChain.contains("IllegalStateException"),
        "Exception hash must reference the logged exception class, got: " + messageChain);
    assertTrue(
        messageChain.contains(EXCEPTION_MESSAGE_PREFIX + traceId),
        "Exception hash must reference the logged exception message, got: " + messageChain);

    long bucket = ((Number) spanRow.get("bucket")).longValue();
    LogEventData infoEvent =
        waitForPersistedLine(
            app.logLinesIoService(), traceId, bucket, INFO_MARKER_PREFIX + traceId);
    assertNotNull(infoEvent, "The line storage must contain the INFO event");
    assertEquals("INFO", infoEvent.getSeverity(), "Logback INFO level must map to severity INFO");
    assertEquals("e2e-user", infoEvent.getUser(), "Line user must come from the Logback MDC");
    assertEquals(
        "logback-verification",
        infoEvent.getAction(),
        "Line action must come from the Logback MDC");
  }

  private Map<String, Object> spansRow(JdbcTemplate jdbcTemplate, String traceId) {
    try {
      return jdbcTemplate.queryForMap(
          "select user_id, service_name, action, has_exception, bucket from spans where id = ?",
          traceId);
    } catch (EmptyResultDataAccessException e) {
      return null;
    }
  }

  private String messageChainExample(JdbcTemplate jdbcTemplate, String traceId) {
    return jdbcTemplate.queryForObject(
        "select eh.message_chain_example from exception_instances ei"
            + " join exception_hashes eh on eh.id = ei.exception_id"
            + " where ei.trace_id = ?",
        String.class,
        traceId);
  }

  /**
   * Finds the persisted line through the server's own read path, polling until it appears: the
   * trace stream is flushed and closed lazily (deferred close), so lines of an in-flight trace may
   * stay unreadable for a couple of seconds after the DB rows are already visible.
   */
  private LogEventData waitForPersistedLine(
      LogLinesIoService logLinesIoService, String traceId, long bucket, String message)
      throws Exception {
    AtomicReference<LogEventData> found = new AtomicReference<>();
    waitFor(
        () -> {
          logLinesIoService.pump(
              traceId,
              bucket,
              event -> {
                if (message.equals(event.getMessage())) {
                  found.set(event);
                  return false;
                }
                return true;
              });
          return found.get() != null;
        },
        Duration.ofSeconds(15),
        "The line storage must contain the INFO event");
    return found.get();
  }

  private Path createNettyConfig(int port) throws IOException {
    Path targetDirectory = Path.of("target");
    Files.createDirectories(targetDirectory);
    Path config = Files.createTempFile(targetDirectory, "dlog-e2e-logback-netty-", ".json");
    Files.writeString(
        config,
        "{\"serverBindingConfig\":{\"port\":"
            + port
            + "},\"restrictedToIps\":[],\"users\":[{\"name\":\"client\",\"password\":\"123\",\"restrictedToIps\":[]}]} ");
    return config.toAbsolutePath();
  }

  private int findFreePort() throws IOException {
    try (ServerSocket socket = new ServerSocket(0)) {
      return socket.getLocalPort();
    }
  }

  private void waitFor(CheckedBooleanSupplier condition, Duration timeout, String failureMessage)
      throws Exception {
    long deadline = System.nanoTime() + timeout.toNanos();
    while (System.nanoTime() < deadline) {
      if (condition.getAsBoolean()) {
        return;
      }
      TimeUnit.MILLISECONDS.sleep(100);
    }
    assertTrue(condition.getAsBoolean(), failureMessage);
  }

  @FunctionalInterface
  private interface CheckedBooleanSupplier {
    boolean getAsBoolean() throws Exception;
  }

  private record RunningDLog(ConfigurableApplicationContext context, JdbcTemplate jdbcTemplate)
      implements AutoCloseable {
    LogLinesIoService logLinesIoService() {
      return context.getBean(LogLinesIoService.class);
    }

    @Override
    public void close() throws Exception {
      try {
        context.getBean(DLogNettyServer.class).stop();
      } finally {
        context.close();
      }
    }
  }
}
