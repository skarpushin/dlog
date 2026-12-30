package org.dlog.e2e;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.testcontainers.utility.MountableFile.forClasspathResource;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.URL;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.Timer;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.config.LoggerConfig;
import org.dlog.client.appender.impl.LogEventDataMapperImpl;
import org.dlog.client.appender.impl.MicroserviceExecutionInfoStaticImpl;
import org.dlog.client.appender.log4j2.DLogAppender;
import org.dlog.client.appender.log4j2.LogEventDataAdapterFactoryLog4j2Impl;
import org.dlog.client.appender.sender.netty.LogEventSenderNettyImpl;
import org.dlog.client.code.DLogContextHolder;
import org.dlog.client.code.api.LogSpan;
import org.dlog.shared.dto.DLogCredentials;
import org.dlog.shared.dto.LogEventData;
import org.dlog.shared.io.LogEventDataIoGsonImpl;
import org.dlog.shared.netty.DLogCredentialsMapper;
import org.dlog.webapp.DLogWebApp;
import org.dlog.webapp.inbound.via_own_server.DLogNettyServer;
import org.dlog.webapp.inbound.via_own_server.IngestionCredentials;
import org.dlog.webapp.logs_persister.FileShard;
import org.dlog.webapp.logs_persister.LogLinesIoService;
import org.junit.jupiter.api.Test;
import org.openqa.selenium.By;
import org.openqa.selenium.TimeoutException;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WebElement;
import org.openqa.selenium.WindowType;
import org.openqa.selenium.chrome.ChromeOptions;
import org.openqa.selenium.remote.RemoteWebDriver;
import org.openqa.selenium.support.ui.ExpectedConditions;
import org.openqa.selenium.support.ui.WebDriverWait;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.MariaDBContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

@Testcontainers
class DLogWebUiE2ETest {
  private static final String DB_PASSWORD = "dlog-e2e-password";
  private static final String OIDC_AUTHORITY = "http://host.testcontainers.internal:";
  private static final String UI_HOST = "host.testcontainers.internal";

  /**
   * Value of the {@code from-datetime} filter which makes the index page request fail, see {@link
   * #openOwnTracePageAndVerify}.
   */
  private static final String MALFORMED_DATE_TIME_FILTER = "e2e-malformed-date-time";

  /** Holds the beginning of the message of the event which {@link #logClientEvent} logs. */
  private static final String LOGGED_EVENT_MARKER = "e2e-logged-event-marker";

  /** Names the Log4j logger whose events the client of the tests sends to the server. */
  private static final String CLIENT_LOGGER_NAME = "org.dlog.e2e.client";

  /** Names the ingestion credential which the client of the tests submits its logs with. */
  private static final String CLIENT_USERNAME = "client";

  private static final String CLIENT_PASSWORD = "123";

  /**
   * Holds a text which no logged event contains, so that a search for it analyzes every candidate.
   */
  private static final String TEXT_NOBODY_LOGGED = "e2e-text-nobody-logged";

  /**
   * Holds how many traces the test of the log contents search inserts without stored lines. Each of
   * their rows names a file shard of its own which does not exist, so the search reads every one on
   * its own, which the slowed-down reading makes long enough for a search to be observed while it
   * runs.
   */
  private static final int QUIET_TRACES_COUNT = 300;

  /** Holds how long the server takes to read the stored lines of one trace, in milliseconds. */
  private static final long LOG_READ_MILLIS = 20;

  /** Holds the default scan window of the "Log contains" search, see IndexPreferences. */
  private static final int DEFAULT_SCAN_LIMIT = 1000;

  /** Finds the number of analyzed traces in the progress message of the page. */
  private static final Pattern ANALYZED_TRACES = Pattern.compile("(\\d+) of at most");

  /** Counts the reads of stored log lines the server made since the counter was last reset. */
  private static final AtomicInteger LOG_READS = new AtomicInteger();

  @Container
  private static final MariaDBContainer<?> MARIADB =
      new MariaDBContainer<>(DockerImageName.parse("mariadb:11.4.5"))
          .withDatabaseName("dlog")
          .withUsername("dlog")
          .withPassword(DB_PASSWORD);

  @Container
  private static final PostgreSQLContainer<?> POSTGRES =
      new PostgreSQLContainer<>(DockerImageName.parse("postgres:17.4-alpine"))
          .withDatabaseName("dlog")
          .withUsername("dlog")
          .withPassword(DB_PASSWORD);

  @Container
  private static final GenericContainer<?> KEYCLOAK =
      new GenericContainer<>(DockerImageName.parse("quay.io/keycloak/keycloak:26.1.4"))
          .withEnv("KC_BOOTSTRAP_ADMIN_USERNAME", "admin")
          .withEnv("KC_BOOTSTRAP_ADMIN_PASSWORD", "admin")
          .withEnv("KC_HOSTNAME_STRICT", "false")
          .withCopyFileToContainer(
              forClasspathResource("keycloak/dlog-realm.json"),
              "/opt/keycloak/data/import/dlog-e2e-realm.json")
          .withCommand("start-dev", "--import-realm")
          .withExposedPorts(8080)
          .waitingFor(
              org.testcontainers.containers.wait.strategy.Wait.forHttp(
                      "/realms/dlog-e2e/.well-known/openid-configuration")
                  .forPort(8080)
                  .forStatusCode(200));

  @Test
  void mariadbDatabaseLoginDisplaysClientEvent() throws Exception {
    runScenario(
        "db-mariadb,login-database",
        MARIADB.getJdbcUrl(),
        MARIADB.getUsername(),
        MARIADB.getPassword(),
        false);
  }

  @Test
  void postgresOidcLoginDisplaysClientEvent() throws Exception {
    runScenario(
        "db-postgresql,login-oidc",
        POSTGRES.getJdbcUrl(),
        POSTGRES.getUsername(),
        POSTGRES.getPassword(),
        true);
  }

  /**
   * The "Log contains" search shows the traces it finds and its progress in the page while it runs.
   * "Stop search" keeps the traces found until then, and the server stops the search when the page
   * is closed before the search is over.
   */
  @Test
  void logContentsSearchShowsFoundTracesAndProgressAndStopsWhenThePageIsClosed() throws Exception {
    int nettyPort = findFreePort();
    try (RunningDLog app =
        startApplication(
            "db-mariadb,login-database",
            MARIADB.getJdbcUrl(),
            MARIADB.getUsername(),
            MARIADB.getPassword(),
            false,
            nettyPort)) {
      ensureClientCredential(app);
      org.testcontainers.Testcontainers.exposeHostPorts(app.port(), KEYCLOAK.getMappedPort(8080));
      try (GenericContainer<?> selenium = startBrowserContainer()) {
        WebDriver driver = createWebDriver(selenium);
        try {
          String traceId = logClientEvent(nettyPort, app.jdbcTemplate());
          openUiAndLogin(driver, app.port(), "e2e-admin");
          // The traces without stored lines make every search run long enough to be observed
          // while it runs
          insertQuietTraces(app.jdbcTemplate());
          searchFromThePageShowsTheTraceWhichCarriesTheNeedleWhileTheSearchRuns(
              driver, app.port(), traceId);
          stoppingTheSearchKeepsTheTracesFound(driver, app.port(), traceId);
          closingThePageStopsTheSearch(driver, app.port());
        } finally {
          driver.quit();
        }
      }
    }
  }

  /**
   * The live updates of the index page are off when the page loads, so a trace which an application
   * logs afterwards does not appear. Once the user switches them on, the page shows the traces
   * which arrived meanwhile, and a trace which an application logs from then on appears on top of
   * the table without the page being loaded again. Once the user switches them off, a further trace
   * does not appear.
   */
  @Test
  void indexPageShowsNewTracesAsTheyArriveOnceLiveUpdatesAreSwitchedOn() throws Exception {
    int nettyPort = findFreePort();
    try (RunningDLog app =
        startApplication(
            "db-mariadb,login-database",
            MARIADB.getJdbcUrl(),
            MARIADB.getUsername(),
            MARIADB.getPassword(),
            false,
            nettyPort)) {
      ensureClientCredential(app);
      org.testcontainers.Testcontainers.exposeHostPorts(app.port(), KEYCLOAK.getMappedPort(8080));
      try (GenericContainer<?> selenium = startBrowserContainer()) {
        WebDriver driver = createWebDriver(selenium);
        try {
          openUiAndLogin(driver, app.port(), "e2e-admin");
          // The page lists the traces of the client of the test only: the own traces of the server
          // would else arrive on top of its table
          driver.get("http://" + UI_HOST + ":" + app.port() + "/?service=e2e-service");
          WebElement toggle = driver.findElement(By.id("live-updates-toggle"));
          assertEquals(
              "false",
              toggle.getDomAttribute("aria-pressed"),
              "The live updates must be off when the page loads: " + pageText(driver));

          // GIVEN: a trace which an application logs while the live updates are off
          String traceBefore = logClientEvent(nettyPort, app.jdbcTemplate());
          TimeUnit.SECONDS.sleep(3);

          // THEN: the page does not show it
          assertFalse(
              showsTrace(driver, traceBefore),
              "A page with the live updates off must not show a trace which arrives: "
                  + pageText(driver));

          // WHEN: the user switches the live updates on
          toggle.click();

          // THEN: the page shows the trace which arrived meanwhile, and the switch says so
          new WebDriverWait(driver, Duration.ofSeconds(15))
              .until(webDriver -> showsTrace(webDriver, traceBefore));
          assertEquals(
              "true",
              toggle.getDomAttribute("aria-pressed"),
              "The switch must be on: " + pageText(driver));
          assertTrue(
              toggle.getText().contains("Live updates on"),
              "The switch must say that the live updates are on: " + toggle.getText());

          // WHEN: an application logs another trace
          String traceAfter = logClientEvent(nettyPort, app.jdbcTemplate());

          // THEN: the page shows it on top of the table, without being loaded again
          new WebDriverWait(driver, Duration.ofSeconds(15))
              .until(webDriver -> showsTrace(webDriver, traceAfter));
          WebElement topRow = driver.findElement(By.cssSelector("#trace-rows tr"));
          assertTrue(
              topRow.getText().contains(traceAfter),
              "The trace which arrived last must be on top of the table: " + topRow.getText());

          // WHEN: the user switches the live updates off, and an application logs one more trace
          toggle.click();
          assertEquals(
              "false", toggle.getDomAttribute("aria-pressed"), "The switch must be off again");
          String traceUnshown = logClientEvent(nettyPort, app.jdbcTemplate());
          TimeUnit.SECONDS.sleep(3);

          // THEN: the page keeps what it showed and does not show the new trace
          assertTrue(showsTrace(driver, traceAfter), "The page must keep the traces it showed");
          assertFalse(
              showsTrace(driver, traceUnshown),
              "A page with the live updates off must not show a trace which arrives: "
                  + pageText(driver));
        } finally {
          driver.quit();
        }
      }
    }
  }

  /**
   * The live updates of a trace page are off when the page loads, so an event which an application
   * logs afterwards does not appear. Once the user switches them on, the page shows the events
   * which arrived meanwhile; an event which an application logs from then on appears without the
   * page being loaded again, and a span which starts in the trace appears in the tree of spans with
   * its events. Once the user switches them off, a further event does not appear.
   */
  @Test
  void tracePageShowsNewEventsAsTheyArriveOnceLiveUpdatesAreSwitchedOn() throws Exception {
    int nettyPort = findFreePort();
    try (RunningDLog app =
        startApplication(
            "db-mariadb,login-database",
            MARIADB.getJdbcUrl(),
            MARIADB.getUsername(),
            MARIADB.getPassword(),
            false,
            nettyPort)) {
      ensureClientCredential(app);
      org.testcontainers.Testcontainers.exposeHostPorts(app.port(), KEYCLOAK.getMappedPort(8080));
      try (GenericContainer<?> selenium = startBrowserContainer()) {
        WebDriver driver = createWebDriver(selenium);
        try (E2eLogClient client = new E2eLogClient(nettyPort)) {
          client.connect();
          openUiAndLogin(driver, app.port(), "e2e-admin");

          // GIVEN: the page of a trace which an application logs into, holding its first event
          try (LogSpan span = DLogContextHolder.rootSpan("live-updates-trace")) {
            String traceId = span.getTraceId();
            client.log("first-event-" + traceId);
            waitForSpanRow(app.jdbcTemplate(), traceId);
            driver.get("http://" + UI_HOST + ":" + app.port() + "/trace/" + traceId);
            WebElement toggle = driver.findElement(By.id("live-updates-toggle"));
            waitUntilShownTextContains(driver, "first-event-" + traceId);
            assertEquals(
                "false",
                toggle.getDomAttribute("aria-pressed"),
                "The live updates must be off when the page loads: " + pageText(driver));
            assertEquals("Showing 1 of 1 events", eventsStatus(driver), pageText(driver));

            // WHEN: the application logs another event while the live updates are off
            String unshownMarker = "live-off-event-" + traceId;
            client.log(unshownMarker);
            TimeUnit.SECONDS.sleep(3);

            // THEN: the page does not show it
            assertFalse(
                pageText(driver).contains(unshownMarker),
                "A page with the live updates off must not show an event which arrives: "
                    + pageText(driver));

            // WHEN: the user switches the live updates on
            new WebDriverWait(driver, Duration.ofSeconds(15))
                .until(ExpectedConditions.elementToBeClickable(toggle));
            toggle.click();

            // THEN: the page shows the event which arrived meanwhile, and the switch says so
            waitUntilShownTextContains(driver, unshownMarker);
            assertEquals(
                "true",
                toggle.getDomAttribute("aria-pressed"),
                "The switch must be on: " + pageText(driver));
            assertTrue(
                toggle.getText().contains("Live updates on"),
                "The switch must say that the live updates are on: " + toggle.getText());
            assertEquals("Showing 2 of 2 events", eventsStatus(driver), pageText(driver));

            // WHEN: the application logs another event
            String liveMarker = "live-event-" + traceId;
            client.log(liveMarker);

            // THEN: the page shows it, without being loaded again
            waitUntilShownTextContains(driver, liveMarker);
            assertEquals("Showing 3 of 3 events", eventsStatus(driver), pageText(driver));

            // WHEN: a span nested in the trace starts and logs an event
            try (LogSpan nested =
                DLogContextHolder.nestedSpan(traceId, span.getSpanId(), "nested-live-action")) {
              client.log("nested-event-" + traceId);
            }

            // THEN: the tree of spans shows the nested span, and the page shows its event
            waitUntilShownTextContains(driver, "nested-live-action");
            waitUntilShownTextContains(driver, "nested-event-" + traceId);
            assertTrue(
                driver.findElement(By.id("spans-count")).getText().contains("2 span(s)"),
                "The tree of spans must show the span which started: " + pageText(driver));
            assertEquals("Showing 4 of 4 events", eventsStatus(driver), pageText(driver));

            // WHEN: the user switches the live updates off, and the application logs one more
            // event
            toggle.click();
            assertEquals(
                "false", toggle.getDomAttribute("aria-pressed"), "The switch must be off again");
            String unwatchedMarker = "unwatched-event-" + traceId;
            client.log(unwatchedMarker);
            TimeUnit.SECONDS.sleep(3);

            // THEN: the page keeps what it showed and does not show the new event
            assertTrue(
                pageText(driver).contains(liveMarker), "The page must keep the events it showed");
            assertFalse(
                pageText(driver).contains(unwatchedMarker),
                "A page with the live updates off must not show an event which arrives: "
                    + pageText(driver));
            assertEquals("Showing 4 of 4 events", eventsStatus(driver), pageText(driver));
          }
        } finally {
          driver.quit();
        }
      }
    }
  }

  /**
   * Searches for the needle from the filter form of the page and expects the page to show the trace
   * which carries it as soon as the search finds it, while the search still runs, and to keep it
   * once the search is over.
   */
  private static void searchFromThePageShowsTheTraceWhichCarriesTheNeedleWhileTheSearchRuns(
      WebDriver driver, int appPort, String traceId) {
    long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
    String lastPage = "";
    boolean found = false;
    // The lines of the trace become readable a few seconds after the event was logged: until then
    // the search analyzes the trace, which is the newest one, without finding the needle, and the
    // search is started again
    while (!found && System.nanoTime() < deadline) {
      driver.get("http://" + UI_HOST + ":" + appPort + "/");
      driver.findElement(By.id("log-contains")).sendKeys(LOGGED_EVENT_MARKER);
      driver.findElement(By.cssSelector("#filter input[type='submit']")).click();
      // The page arrives before the search ran: it watches the search through its stream
      assertTrue(
          driver.getCurrentUrl().contains("search-id="),
          "The page must watch the search: " + driver.getCurrentUrl());
      assertTrue(
          driver.findElements(By.id("log-search-stop")).size() == 1,
          "The page must offer to stop the search which runs: " + pageText(driver));
      new WebDriverWait(driver, Duration.ofSeconds(10))
          .until(
              webDriver ->
                  showsTrace(webDriver, traceId)
                      || analyzedTraces(webDriver) >= 3
                      || searchIsOver(webDriver));
      found = showsTrace(driver, traceId);
      lastPage = pageText(driver);
    }
    if (!found) {
      fail(
          "The log contents search started from the page did not find the trace with the needle. "
              + "The last page says: "
              + lastPage);
    }

    // THEN: the page shows the trace while the search still goes on behind it and reports its
    // progress
    new WebDriverWait(driver, Duration.ofSeconds(10))
        .until(
            webDriver ->
                webDriver
                    .findElement(By.id("log-search-message"))
                    .getText()
                    .matches(".*\\d+ matches? found so far.*"));
    assertTrue(
        !searchIsOver(driver),
        "The search must still run while the page shows the trace it found: " + pageText(driver));

    // AND: once the search is over, the page says how far the search got and keeps the trace
    new WebDriverWait(driver, Duration.ofSeconds(30)).until(DLogWebUiE2ETest::searchIsOver);
    String page = pageText(driver);
    assertTrue(page.contains("Log contents were searched in"), page);
    assertTrue(
        showsTrace(driver, traceId), "The page must keep the trace the search found: " + page);
  }

  /**
   * Expects "Stop search" to end the search and the page to keep the traces the search found until
   * then.
   */
  private static void stoppingTheSearchKeepsTheTracesFound(
      WebDriver driver, int appPort, String traceId) throws Exception {
    // GIVEN: a page which searches for the needle again and found its trace as the first one
    LOG_READS.set(0);
    driver.get("http://" + UI_HOST + ":" + appPort + "/");
    driver.findElement(By.id("log-contains")).sendKeys(LOGGED_EVENT_MARKER);
    driver.findElement(By.cssSelector("#filter input[type='submit']")).click();
    new WebDriverWait(driver, Duration.ofSeconds(30))
        .until(webDriver -> showsTrace(webDriver, traceId));

    // WHEN: the user stops the search while it goes on behind the trace found
    assertTrue(
        !searchIsOver(driver), "The search must still run when it is stopped: " + pageText(driver));
    driver.findElement(By.id("log-search-stop")).click();

    // THEN: the page says that the search was stopped and keeps the trace found
    new WebDriverWait(driver, Duration.ofSeconds(10))
        .until(webDriver -> pageText(webDriver).contains("because the search was stopped"));
    String page = pageText(driver);
    assertTrue(
        showsTrace(driver, traceId),
        "The page must keep the trace the search found before it was stopped: " + page);

    // AND: the server stops the search instead of reading the lines of every trace
    int readsWhenStopped = logReadsOnceTheyStop();
    assertTrue(
        readsWhenStopped < QUIET_TRACES_COUNT,
        "The server must stop the search, but it read the lines of "
            + readsWhenStopped
            + " traces");
  }

  private static void closingThePageStopsTheSearch(WebDriver driver, int appPort) throws Exception {
    // GIVEN: a page which searches for a text nobody logged
    LOG_READS.set(0);
    driver.get("http://" + UI_HOST + ":" + appPort + "/");
    driver.findElement(By.id("log-contains")).sendKeys(TEXT_NOBODY_LOGGED);
    String searchTab = driver.getWindowHandle();
    // a second tab keeps the browser alive once the page of the search is closed
    driver.switchTo().newWindow(WindowType.TAB);
    String otherTab = driver.getWindowHandle();
    driver.switchTo().window(searchTab);
    driver.findElement(By.cssSelector("#filter input[type='submit']")).click();

    // THEN: the page shows the progress of the search while it runs
    String progress =
        new WebDriverWait(driver, Duration.ofSeconds(30))
            .until(
                webDriver -> {
                  int analyzed = analyzedTraces(webDriver);
                  return analyzed > 0
                      ? webDriver.findElement(By.id("log-search-message")).getText()
                      : null;
                });
    assertTrue(
        progress.matches(".* of at most " + DEFAULT_SCAN_LIMIT + " traces analyzed.*"),
        "The page must show how many traces were analyzed: " + progress);
    WebElement progressBar = driver.findElement(By.id("log-search-progress"));
    assertTrue(progressBar.isDisplayed(), "The page must show the progress bar of the search");
    assertEquals(
        String.valueOf(DEFAULT_SCAN_LIMIT),
        progressBar.getDomAttribute("max"),
        "The progress bar must be scaled to the scan window");

    // WHEN: the page is closed while the search runs
    int readsWhenClosed = LOG_READS.get();
    assertTrue(readsWhenClosed > 0, "The search must have started before the page is closed");
    driver.close();
    driver.switchTo().window(otherTab);

    // THEN: the server stops the search instead of reading the lines of every trace
    int readsWhenStopped = logReadsOnceTheyStop();
    assertTrue(
        readsWhenStopped < QUIET_TRACES_COUNT,
        "The search must stop soon after the page was closed, but the server read the lines of "
            + readsWhenStopped
            + " traces ("
            + readsWhenClosed
            + " of them before the page was closed)");
  }

  /** Tells whether the page shows the link to the trace with the given id. */
  private static boolean showsTrace(WebDriver driver, String traceId) {
    return driver.findElements(By.linkText(traceId)).size() == 1;
  }

  /** Tells whether the log-contents search which the page watches is over. */
  private static boolean searchIsOver(WebDriver driver) {
    return driver.findElements(By.id("log-search-progress")).isEmpty();
  }

  /**
   * Returns how many traces the page says its log-contents search analyzed; {@code 0} while it
   * reports nothing but the start of the search.
   */
  private static int analyzedTraces(WebDriver driver) {
    List<WebElement> messages = driver.findElements(By.id("log-search-message"));
    if (messages.isEmpty()) {
      return 0;
    }
    Matcher matcher = ANALYZED_TRACES.matcher(messages.get(0).getText());
    return matcher.find() ? Integer.parseInt(matcher.group(1)) : 0;
  }

  /** Returns the text of the body of the page. */
  private static String pageText(WebDriver driver) {
    return driver.findElement(By.tagName("body")).getText();
  }

  /**
   * Inserts traces without stored lines, an hour old so that they do not push the traces of the
   * other tests out of the first page of the index. Their ids are as long as the id columns of a
   * span, which take ten characters. Each trace gets a row in the block directory which names a
   * file shard of its own, which does not exist, so that a log-contents search reads once for it.
   */
  private static void insertQuietTraces(JdbcTemplate jdbcTemplate) {
    long finishedAt = System.currentTimeMillis() - Duration.ofHours(1).toMillis();
    List<Object[]> spanRows = new ArrayList<>(QUIET_TRACES_COUNT);
    List<Object[]> blockRows = new ArrayList<>(QUIET_TRACES_COUNT);
    for (int i = 0; i < QUIET_TRACES_COUNT; i++) {
      String id = "e2eq" + String.format("%06d", i);
      spanRows.add(
          new Object[] {
            id, null, id, finishedAt, finishedAt, "e2e-quiet-service", "1.0", Boolean.FALSE
          });
      blockRows.add(new Object[] {1000 + i, id});
    }
    jdbcTemplate.batchUpdate(
        """
        INSERT INTO spans (id, parent_span_id, trace_id, started_at, finished_at,
            service_name, service_version, has_exception)
        VALUES (?, ?, ?, ?, ?, ?, ?, ?)
        """,
        spanRows);
    jdbcTemplate.batchUpdate(
        """
        INSERT INTO file_shard_blocks (file_shard_date, file_shard_index, block_offset,
            compressed_size, trace_id)
        VALUES (CURRENT_DATE, ?, 0, 1, ?)
        """,
        blockRows);
  }

  /**
   * Waits until the server stops reading the stored lines and returns how many reads it made
   * meanwhile.
   */
  private static int logReadsOnceTheyStop() throws InterruptedException {
    int lastReads = LOG_READS.get();
    long lastChangeAt = System.nanoTime();
    long quietPeriod = Duration.ofSeconds(1).toNanos();
    while (System.nanoTime() - lastChangeAt < quietPeriod) {
      TimeUnit.MILLISECONDS.sleep(50);
      int reads = LOG_READS.get();
      if (reads != lastReads) {
        lastReads = reads;
        lastChangeAt = System.nanoTime();
      }
    }
    return lastReads;
  }

  private void runScenario(
      String profiles, String jdbcUrl, String dbUsername, String dbPassword, boolean oidc)
      throws Exception {
    int nettyPort = findFreePort();
    try (RunningDLog app =
        startApplication(profiles, jdbcUrl, dbUsername, dbPassword, oidc, nettyPort)) {
      ensureClientCredential(app);
      org.testcontainers.Testcontainers.exposeHostPorts(app.port(), KEYCLOAK.getMappedPort(8080));
      try (GenericContainer<?> selenium = startBrowserContainer()) {
        WebDriver driver = createWebDriver(selenium);
        try {
          String traceId = logClientEvent(nettyPort, app.jdbcTemplate());
          openUiAndLogin(driver, app.port(), oidc ? "e2e-dlog" : "e2e-admin");
          String page = driver.findElement(By.tagName("body")).getText();
          assertTrue(page.contains("e2e-service"), "The UI should show the client event service");
          assertTrue(page.contains(traceId), "The UI should show the client event trace");
          assertTrue(page.contains("e2e-user"), "The UI should show the client event user");
          driver.findElement(By.linkText(traceId)).click();
          waitUntilPageContains(driver, "e2e-logged-event-marker-" + traceId);
          openExceptionDetailsInNewTabAndVerify(
              driver, By.cssSelector("#events a.exc-details-link"), traceId);
          openExceptionsPageAndVerify(driver, app.port());
          openExceptionDetailsFromTracesListAndVerify(driver, app.port(), traceId);
          openOwnTracePageAndVerify(driver, app);
          manageIngestionCredentialsFromThePageAndVerify(driver, app);
        } finally {
          driver.quit();
        }
      }
    }
  }

  private RunningDLog startApplication(
      String profiles,
      String jdbcUrl,
      String dbUsername,
      String dbPassword,
      boolean oidc,
      int nettyPort) {
    SpringApplicationBuilder builder =
        new SpringApplicationBuilder(
                DLogWebApp.class, OidcClientRegistrationConfig.class, SlowLogReadsConfig.class)
            .web(WebApplicationType.SERVLET)
            .properties("spring.main.banner-mode=off");
    String[] arguments = {
      "--spring.profiles.active=" + profiles,
      "--spring.datasource.url=" + jdbcUrl,
      "--spring.datasource.username=" + dbUsername,
      "--spring.datasource.password=" + dbPassword,
      "--server.port=0",
      "--netty.server.port=" + nettyPort,
      "--logdata.storage.base-path=target/e2e-log-data"
    };
    ConfigurableApplicationContext context = builder.run(arguments);
    JdbcTemplate jdbcTemplate = context.getBean(JdbcTemplate.class);
    int port = context.getEnvironment().getProperty("local.server.port", Integer.class);
    if (!oidc) {
      // The databases are shared by the tests of this class, so the user of an earlier test may
      // still exist
      jdbcTemplate.update("delete from authorities where username = ?", "e2e-admin");
      jdbcTemplate.update("delete from users where username = ?", "e2e-admin");
      jdbcTemplate.update(
          "insert into users (username, password, enabled) values (?, ?, ?)",
          "e2e-admin",
          "{noop}" + DB_PASSWORD,
          true);
      jdbcTemplate.update(
          "insert into authorities (username, authority) values (?, ?)", "e2e-admin", "ROLE_ADMIN");
    }
    return new RunningDLog(context, jdbcTemplate, port, nettyPort);
  }

  /**
   * Makes sure the client of the test can submit its logs: the server accepts only the clients of
   * the credentials stored for the ingestion of logs. The databases are shared by the tests of this
   * class, so the credential may exist already.
   */
  private static void ensureClientCredential(RunningDLog app) {
    IngestionCredentials credentials = app.context().getBean(IngestionCredentials.class);
    boolean stored =
        credentials.findAll().stream()
            .anyMatch(credential -> CLIENT_USERNAME.equals(credential.getUsername()));
    if (!stored) {
      credentials.add(CLIENT_USERNAME, CLIENT_PASSWORD);
    }
  }

  private GenericContainer<?> startBrowserContainer() {
    GenericContainer<?> selenium =
        new GenericContainer<>(DockerImageName.parse("selenium/standalone-chrome:4.29.0-20250222"))
            .withExposedPorts(4444)
            .waitingFor(
                org.testcontainers.containers.wait.strategy.Wait.forHttp("/status")
                    .forPort(4444)
                    .forStatusCode(200));
    selenium.start();
    return selenium;
  }

  private WebDriver createWebDriver(GenericContainer<?> selenium) throws Exception {
    ChromeOptions options = new ChromeOptions();
    options.addArguments("--no-sandbox", "--disable-dev-shm-usage");
    URL seleniumUrl =
        URI.create("http://" + selenium.getHost() + ":" + selenium.getMappedPort(4444)).toURL();
    return new RemoteWebDriver(seleniumUrl, options);
  }

  /** Refreshes the page until its body contains the given text. */
  /**
   * Waits until the page shows the text while the page stays as it is, which a page whose live
   * updates fill it in needs: unlike {@link #waitUntilPageContains}, it never loads the page again.
   */
  private static void waitUntilShownTextContains(WebDriver driver, String text) {
    try {
      new WebDriverWait(driver, Duration.ofSeconds(15))
          .until(webDriver -> pageText(webDriver).contains(text));
    } catch (TimeoutException e) {
      throw new AssertionError(
          "The page did not show '"
              + text
              + "' without being loaded again. Page text: "
              + pageText(driver),
          e);
    }
  }

  private static void waitUntilPageContains(WebDriver driver, String text) {
    try {
      new WebDriverWait(driver, Duration.ofSeconds(15))
          .until(
              webDriver -> {
                webDriver.navigate().refresh();
                return webDriver.findElement(By.tagName("body")).getText().contains(text);
              });
    } catch (TimeoutException e) {
      throw new AssertionError(
          "The page did not show '" + text + "' in time. Page text: " + pageText(driver), e);
    }
  }

  private void openExceptionsPageAndVerify(WebDriver driver, int appPort) {
    driver.get("http://" + UI_HOST + ":" + appPort + "/exceptions");
    waitUntilPageContains(driver, "IllegalStateException");
    String page = driver.findElement(By.tagName("body")).getText();
    assertTrue(
        page.contains("IllegalStateException"),
        "The exceptions page should list the logged exception");
    assertTrue(page.contains("e2e-user"), "The exceptions page should list the affected user");
    assertTrue(
        page.contains("e2e-service"), "The exceptions page should list the affected service");
  }

  /**
   * The "open exception details" icon of the logged exception opens the exception details page in a
   * new tab, and the page which shows the icon stays open in its own tab.
   */
  private void openExceptionDetailsInNewTabAndVerify(
      WebDriver driver, By detailsLinkLocator, String traceId) {
    // GIVEN: the page shows the "open exception details" icon of the logged exception
    String pageTab = driver.getWindowHandle();
    WebDriverWait wait = new WebDriverWait(driver, Duration.ofSeconds(15));
    WebElement detailsLink = wait.until(webDriver -> webDriver.findElement(detailsLinkLocator));

    // WHEN: the icon is clicked
    detailsLink.click();

    // THEN: the exception details page opens in a new tab, the page of the icon stays open
    Set<String> tabs =
        wait.until(
            webDriver -> {
              Set<String> opened = new HashSet<>(webDriver.getWindowHandles());
              return opened.size() > 1 ? opened : null;
            });
    assertTrue(tabs.contains(pageTab), "The page which shows the icon must stay open");
    tabs.remove(pageTab);
    assertEquals(1, tabs.size(), "The icon must open exactly one new tab");
    driver.switchTo().window(tabs.iterator().next());
    wait.until(webDriver -> webDriver.getCurrentUrl().contains("/exception/"));
    waitUntilPageContains(driver, "e2e-exception-message-" + traceId);
    driver.close();
    driver.switchTo().window(pageTab);
  }

  /**
   * The exceptions popup of the traces list shows the same icon for the logged exception, and it
   * opens the exception details page in a new tab too.
   */
  private void openExceptionDetailsFromTracesListAndVerify(
      WebDriver driver, int appPort, String traceId) {
    driver.get("http://" + UI_HOST + ":" + appPort + "/");
    By exceptionsLink = By.cssSelector("a.exc-link[data-trace-id='" + traceId + "']");
    // the exceptions mark of the trace reaches the list with the deferred span update
    new WebDriverWait(driver, Duration.ofSeconds(15))
        .until(
            webDriver -> {
              boolean listed = !webDriver.findElements(exceptionsLink).isEmpty();
              if (!listed) {
                webDriver.navigate().refresh();
              }
              return listed;
            });
    driver.findElement(exceptionsLink).click();
    openExceptionDetailsInNewTabAndVerify(
        driver, By.cssSelector("#exc-content a.exc-details-link"), traceId);
  }

  /**
   * DLog sends its own log events into itself: a request which fails inside a controller of the
   * WebUI leaves a trace of the service {@code dlog}, and the page of that trace shows the error
   * the backend logged while serving the request.
   */
  private void openOwnTracePageAndVerify(WebDriver driver, RunningDLog app) throws Exception {
    // GIVEN: the index page is requested with a malformed date-time filter, so the controller
    // throws and the backend logs the exception of the request
    long requestedAt = System.currentTimeMillis();
    driver.get(
        "http://" + UI_HOST + ":" + app.port() + "/?from-datetime=" + MALFORMED_DATE_TIME_FILTER);

    // WHEN: the trace of that request is opened
    JdbcTemplate jdbcTemplate = app.jdbcTemplate();
    AtomicReference<String> traceId = new AtomicReference<>();
    waitFor(
        () -> {
          List<String> traceIds =
              jdbcTemplate.queryForList(
                  """
                      SELECT trace_id
                      FROM spans
                      WHERE service_name = 'dlog' AND action = 'GET /' AND started_at >= ?
                      ORDER BY started_at DESC
                      """,
                  String.class,
                  requestedAt);
          traceId.set(traceIds.isEmpty() ? null : traceIds.get(0));
          return traceId.get() != null;
        },
        Duration.ofSeconds(15),
        "The server did not persist the trace of its own request");
    driver.get("http://" + UI_HOST + ":" + app.port() + "/trace/" + traceId.get());

    // THEN: the page shows what the backend logged for the request, and its exception message
    // quotes the malformed filter value
    waitUntilPageContains(driver, MALFORMED_DATE_TIME_FILTER);
  }

  private void openUiAndLogin(WebDriver driver, int appPort, String username) {
    driver.get("http://" + UI_HOST + ":" + appPort + "/");
    WebDriverWait wait = new WebDriverWait(driver, Duration.ofSeconds(30));
    try {
      wait.until(
          webDriver ->
              webDriver.findElements(By.name("username")).size() > 0
                  || webDriver
                          .findElements(By.cssSelector("a[href*='/oauth2/authorization/']"))
                          .size()
                      > 0);
    } catch (TimeoutException e) {
      String pageSource = driver.getPageSource();
      throw new AssertionError(
          "OIDC provider login page did not load. Current URL: "
              + driver.getCurrentUrl()
              + "; page text: "
              + driver.findElement(By.tagName("body")).getText()
              + "; page source: "
              + pageSource.substring(0, Math.min(2000, pageSource.length())),
          e);
    }
    if (driver.findElements(By.name("username")).isEmpty()) {
      driver.findElement(By.cssSelector("a[href*='/oauth2/authorization/']")).click();
      wait.until(webDriver -> webDriver.findElements(By.name("username")).size() > 0);
    }
    driver.findElement(By.name("username")).sendKeys(username);
    driver.findElement(By.name("password")).sendKeys(DB_PASSWORD);
    driver.findElement(By.cssSelector("button[type='submit'], input[type='submit']")).click();
    try {
      wait.until(webDriver -> webDriver.findElements(By.id("filter")).size() > 0);
    } catch (TimeoutException e) {
      throw new AssertionError(
          "Login did not return to the DLog trace page. Current URL: "
              + driver.getCurrentUrl()
              + "; page text: "
              + driver.findElement(By.tagName("body")).getText(),
          e);
    }
  }

  private String logClientEvent(int nettyPort, JdbcTemplate jdbcTemplate) throws Exception {
    try (E2eLogClient client = new E2eLogClient(nettyPort)) {
      client.connect();

      String traceId;
      try (LogSpan span = DLogContextHolder.rootSpan("browser-verification")) {
        span.setUser("e2e-user");
        traceId = span.getTraceId();
        client.log(LOGGED_EVENT_MARKER + "-" + traceId);
        LogManager.getLogger(CLIENT_LOGGER_NAME)
            .error(
                "e2e-logged-exception-marker-" + traceId,
                new IllegalStateException("e2e-exception-message-" + traceId));
      }

      waitForSpanRow(jdbcTemplate, traceId);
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
    }
  }

  /** Waits until the server persisted the span row of the trace, which its first event creates. */
  private void waitForSpanRow(JdbcTemplate jdbcTemplate, String traceId) throws Exception {
    waitFor(
        () ->
            jdbcTemplate.queryForObject(
                    "select count(*) from spans where id = ?", Integer.class, traceId)
                > 0,
        Duration.ofSeconds(15),
        "The server did not persist the Log4j event");
  }

  /** Returns the line of the trace page which says how many events it shows. */
  private static String eventsStatus(WebDriver driver) {
    return driver.findElement(By.id("events-status")).getText();
  }

  /**
   * The client of the tests: while it is open, the events of the Log4j logger {@link
   * #CLIENT_LOGGER_NAME} travel to the server as the events of the service {@code e2e-service}.
   */
  private final class E2eLogClient implements AutoCloseable {
    private final Timer timer = new Timer("dlog-e2e-client", true);
    private final LogEventSenderNettyImpl sender;
    private final LoggerContext loggerContext = (LoggerContext) LogManager.getContext(false);
    private final org.apache.logging.log4j.core.config.Configuration configuration =
        loggerContext.getConfiguration();
    private final LoggerConfig loggerConfig =
        new LoggerConfig(CLIENT_LOGGER_NAME, Level.INFO, false);
    private final DLogAppender appender = DLogAppender.createAppender("DLogE2E", null);

    E2eLogClient(int nettyPort) {
      sender =
          new LogEventSenderNettyImpl("localhost", nettyPort, new LogEventDataIoGsonImpl(), timer);
    }

    /** Connects to the server and starts sending it the events of the logger of the tests. */
    void connect() throws Exception {
      appender.start();
      configuration.addAppender(appender);
      loggerConfig.addAppender(appender, Level.INFO, null);
      configuration.addLogger(CLIENT_LOGGER_NAME, loggerConfig);
      loggerContext.updateLoggers();

      appender.setLogEventDataAdapterFactory(new LogEventDataAdapterFactoryLog4j2Impl());
      appender.setLogEventSender(sender);
      appender.setLogEventDataMapper(
          new LogEventDataMapperImpl(
              new MicroserviceExecutionInfoStaticImpl("e2e-service", "1", "127.0.0.1", "e2e")));
      appender.enable();

      sender.connectAsync(
          DLogCredentialsMapper.map(new DLogCredentials(CLIENT_USERNAME, CLIENT_PASSWORD)));
      waitFor(() -> sender.isCanSend(), Duration.ofSeconds(15), "The client did not authenticate");
    }

    /** Logs one event into the span which is open on this thread. */
    void log(String message) {
      LogManager.getLogger(CLIENT_LOGGER_NAME).info(message);
    }

    /** Stops sending the events of the logger of the tests and disconnects from the server. */
    @Override
    public void close() {
      appender.disable();
      sender.disconnect();
      timer.cancel();
      configuration.removeLogger(CLIENT_LOGGER_NAME);
      configuration.getAppenders().remove("DLogE2E");
      loggerContext.updateLoggers();
      appender.stop();
    }
  }

  /**
   * The Credentials page adds a credential, changes its password and deletes it, and the ingestion
   * server accepts the clients which submit their logs with it accordingly.
   */
  private void manageIngestionCredentialsFromThePageAndVerify(WebDriver driver, RunningDLog app)
      throws Exception {
    String username = "e2e-ui-client";
    String password = "e2e-ui-password";
    String newPassword = "e2e-ui-new-password";
    driver.get("http://" + UI_HOST + ":" + app.port() + "/ingestion-credentials");
    waitUntilPageContains(driver, "Ingestion credentials");

    // WHEN: a credential is added on the page
    driver.findElement(addFormControl("input[name='username']")).sendKeys(username);
    driver.findElement(addFormControl("input[name='password']")).sendKeys(password);
    driver.findElement(addFormControl("button")).click();
    waitUntilPageContains(driver, "Added.");

    // THEN: a client which submits its logs with it is accepted
    assertTrue(clientIsAccepted(app, username, password), "The added credential must be accepted");

    // WHEN: its password is changed on the page
    driver
        .findElement(rowControl(username, "password", "input[@name='password']"))
        .sendKeys(newPassword);
    driver.findElement(rowControl(username, "password", "button")).click();
    waitUntilPageContains(driver, "Password changed.");

    // THEN: the old password is refused and the new one is accepted
    assertFalse(clientIsAccepted(app, username, password), "The old password must be refused");
    assertTrue(
        clientIsAccepted(app, username, newPassword), "The changed password must be accepted");

    // WHEN: it is deleted on the page and the confirmation is accepted
    driver.findElement(rowControl(username, "delete", "button")).click();
    new WebDriverWait(driver, Duration.ofSeconds(10))
        .until(ExpectedConditions.alertIsPresent())
        .accept();
    waitUntilPageContains(driver, "Deleted.");
    assertFalse(
        pageText(driver).contains(username), "The credential must be gone: " + pageText(driver));

    // THEN: no client can submit logs with it anymore
    assertFalse(
        clientIsAccepted(app, username, newPassword), "The deleted credential must be refused");
  }

  /** Finds a control of the form which adds a credential on the Credentials page. */
  private static By addFormControl(String selector) {
    return By.cssSelector("form[action='/ingestion-credentials'] " + selector);
  }

  /** Finds a control of the row of the given username on the Credentials page. */
  private static By rowControl(String username, String actionPart, String controlSelector) {
    return By.xpath(
        "//tr[td[text()='"
            + username
            + "']]//form[contains(@action,'/"
            + actionPart
            + "')]/"
            + controlSelector);
  }

  /**
   * Tells whether the ingestion server accepts a client which submits its logs with the given
   * credentials. The client connects and reports whether the server confirmed the credentials.
   */
  private static boolean clientIsAccepted(RunningDLog app, String username, String password)
      throws Exception {
    Timer timer = new Timer("dlog-e2e-credentials-probe", true);
    LogEventSenderNettyImpl sender =
        new LogEventSenderNettyImpl(
            "localhost", app.nettyPort(), new LogEventDataIoGsonImpl(), timer);
    try {
      sender.connectAsync(DLogCredentialsMapper.map(new DLogCredentials(username, password)));
      return becomesTrue(() -> sender.isCanSend(), Duration.ofSeconds(5));
    } finally {
      sender.disconnect();
      timer.cancel();
    }
  }

  /** Waits up to the given time for the condition to become true; tells whether it did. */
  private static boolean becomesTrue(CheckedBooleanSupplier condition, Duration timeout)
      throws Exception {
    long deadline = System.nanoTime() + timeout.toNanos();
    while (System.nanoTime() < deadline) {
      if (condition.getAsBoolean()) {
        return true;
      }
      TimeUnit.MILLISECONDS.sleep(100);
    }
    return condition.getAsBoolean();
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

  private record RunningDLog(
      ConfigurableApplicationContext context, JdbcTemplate jdbcTemplate, int port, int nettyPort)
      implements AutoCloseable {
    @Override
    public void close() throws Exception {
      try {
        context.getBean(DLogNettyServer.class).stop();
      } finally {
        context.close();
      }
    }
  }

  @Configuration(proxyBeanMethods = false)
  static class OidcClientRegistrationConfig {
    @Bean
    ClientRegistrationRepository clientRegistrationRepository() {
      int keycloakPort = KEYCLOAK.getMappedPort(8080);
      String realm = "/realms/dlog-e2e";
      String issuer = OIDC_AUTHORITY + keycloakPort + realm;
      String backChannel = "http://localhost:" + keycloakPort + realm;
      ClientRegistration registration =
          ClientRegistration.withRegistrationId("dlog")
              .clientId("dlog-e2e")
              .clientSecret("dlog-e2e-secret")
              .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
              .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
              .redirectUri("{baseUrl}/login/oauth2/code/{registrationId}")
              .scope("openid", "profile", "email")
              .authorizationUri(issuer + "/protocol/openid-connect/auth")
              .tokenUri(backChannel + "/protocol/openid-connect/token")
              .jwkSetUri(backChannel + "/protocol/openid-connect/certs")
              .issuerUri(issuer)
              .clientName("DLog E2E")
              .build();
      return new InMemoryClientRegistrationRepository(registration);
    }
  }

  /** Makes the server count and slow down its reads of stored log lines, see {@link #LOG_READS}. */
  @Configuration(proxyBeanMethods = false)
  static class SlowLogReadsConfig {

    @Bean
    static BeanPostProcessor slowLogReadsPostProcessor() {
      return new BeanPostProcessor() {
        @Override
        public Object postProcessAfterInitialization(Object bean, String beanName) {
          if (bean instanceof LogLinesIoService logLinesIoService) {
            return new SlowLogLinesIoService(logLinesIoService);
          }
          return bean;
        }
      };
    }
  }

  /**
   * The storage of the log lines of the server with every read counted and slowed down. A read is
   * either the lines of one trace or the lines of a whole file shard, the two kinds the
   * log-contents search reads.
   */
  static class SlowLogLinesIoService implements LogLinesIoService {
    private final LogLinesIoService delegate;

    SlowLogLinesIoService(LogLinesIoService delegate) {
      this.delegate = delegate;
    }

    @Override
    public void pump(String traceId, Function<LogEventData, Boolean> consumer) {
      countAndSlowDownRead();
      delegate.pump(traceId, consumer);
    }

    @Override
    public void pumpFileShardJson(FileShard fileShard, Function<String, Boolean> consumer) {
      countAndSlowDownRead();
      delegate.pumpFileShardJson(fileShard, consumer);
    }

    private static void countAndSlowDownRead() {
      LOG_READS.incrementAndGet();
      try {
        TimeUnit.MILLISECONDS.sleep(LOG_READ_MILLIS);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
    }

    @Override
    public void persistLogEvent(LogEventData dto) {
      delegate.persistLogEvent(dto);
    }

    @Override
    public void persistLogEvents(Collection<LogEventData> events) {
      delegate.persistLogEvents(events);
    }

    @Override
    public long deleteFileShard(FileShard fileShard) {
      return delegate.deleteFileShard(fileShard);
    }

    @Override
    public boolean isFileShardOpen(FileShard fileShard) {
      return delegate.isFileShardOpen(fileShard);
    }

    @Override
    public List<LocalDate> findFileShardDates() {
      return delegate.findFileShardDates();
    }

    @Override
    public List<FileShard> findFileShards(LocalDate date) {
      return delegate.findFileShards(date);
    }

    @Override
    public Map<String, List<FileShard>> findFileShardsOfTraces(Collection<String> traceIds) {
      return delegate.findFileShardsOfTraces(traceIds);
    }

    @Override
    public void pumpJson(String traceId, Function<String, Boolean> consumer) {
      delegate.pumpJson(traceId, consumer);
    }

    @Override
    public void deleteAll() {
      delegate.deleteAll();
    }

    @Override
    public void close() {
      delegate.close();
    }
  }
}
