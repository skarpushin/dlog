package org.dlog.e2e;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.testcontainers.utility.MountableFile.forClasspathResource;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.Timer;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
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
import org.dlog.shared.io.LogEventDataIoGsonImpl;
import org.dlog.shared.netty.DLogCredentialsMapper;
import org.dlog.webapp.DLogWebApp;
import org.dlog.webapp.inbound.via_own_server.DLogNettyServer;
import org.junit.jupiter.api.Test;
import org.openqa.selenium.By;
import org.openqa.selenium.TimeoutException;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WebElement;
import org.openqa.selenium.chrome.ChromeOptions;
import org.openqa.selenium.remote.RemoteWebDriver;
import org.openqa.selenium.support.ui.WebDriverWait;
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

  private void runScenario(
      String profiles, String jdbcUrl, String dbUsername, String dbPassword, boolean oidc)
      throws Exception {
    int nettyPort = findFreePort();
    Path nettyConfig = createNettyConfig(nettyPort);
    try (RunningDLog app =
        startApplication(profiles, jdbcUrl, dbUsername, dbPassword, oidc, nettyConfig)) {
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
        } finally {
          driver.quit();
        }
      }
    } finally {
      Files.deleteIfExists(nettyConfig);
    }
  }

  private RunningDLog startApplication(
      String profiles,
      String jdbcUrl,
      String dbUsername,
      String dbPassword,
      boolean oidc,
      Path nettyConfig) {
    SpringApplicationBuilder builder =
        new SpringApplicationBuilder(DLogWebApp.class, OidcClientRegistrationConfig.class)
            .web(WebApplicationType.SERVLET)
            .properties("spring.main.banner-mode=off");
    String[] arguments = {
      "--spring.profiles.active=" + profiles,
      "--spring.datasource.url=" + jdbcUrl,
      "--spring.datasource.username=" + dbUsername,
      "--spring.datasource.password=" + dbPassword,
      "--server.port=0",
      "--netty.server.config.file-location=" + nettyConfig,
      "--logdata.storage.base-path=target/e2e-log-data"
    };
    ConfigurableApplicationContext context = builder.run(arguments);
    JdbcTemplate jdbcTemplate = context.getBean(JdbcTemplate.class);
    int port = context.getEnvironment().getProperty("local.server.port", Integer.class);
    if (!oidc) {
      jdbcTemplate.update(
          "insert into users (username, password, enabled) values (?, ?, ?)",
          "e2e-admin",
          "{noop}" + DB_PASSWORD,
          true);
      jdbcTemplate.update(
          "insert into authorities (username, authority) values (?, ?)", "e2e-admin", "ROLE_ADMIN");
    }
    return new RunningDLog(context, jdbcTemplate, port);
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
  private static void waitUntilPageContains(WebDriver driver, String text) {
    new WebDriverWait(driver, Duration.ofSeconds(15))
        .until(
            webDriver -> {
              webDriver.navigate().refresh();
              return webDriver.findElement(By.tagName("body")).getText().contains(text);
            });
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
      throw new AssertionError(
          "OIDC provider login page did not load. Current URL: "
              + driver.getCurrentUrl()
              + "; page text: "
              + driver.findElement(By.tagName("body")).getText(),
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
    Timer timer = new Timer("dlog-e2e-client", true);
    LogEventSenderNettyImpl sender =
        new LogEventSenderNettyImpl("localhost", nettyPort, new LogEventDataIoGsonImpl(), timer);
    LoggerContext loggerContext = (LoggerContext) LogManager.getContext(false);
    org.apache.logging.log4j.core.config.Configuration configuration =
        loggerContext.getConfiguration();
    String loggerName = "org.dlog.e2e.client";
    LoggerConfig loggerConfig = new LoggerConfig(loggerName, Level.INFO, false);
    DLogAppender appender = DLogAppender.createAppender("DLogE2E", null);
    try {
      appender.start();
      configuration.addAppender(appender);
      loggerConfig.addAppender(appender, Level.INFO, null);
      configuration.addLogger(loggerName, loggerConfig);
      loggerContext.updateLoggers();

      appender.setLogEventDataAdapterFactory(new LogEventDataAdapterFactoryLog4j2Impl());
      appender.setLogEventSender(sender);
      appender.setLogEventDataMapper(
          new LogEventDataMapperImpl(
              new MicroserviceExecutionInfoStaticImpl("e2e-service", "1", "127.0.0.1", "e2e")));
      appender.enable();

      sender.connectAsync(DLogCredentialsMapper.map(new DLogCredentials("client", "123")));
      waitFor(() -> sender.isCanSend(), Duration.ofSeconds(15), "The client did not authenticate");

      String traceId;
      try (LogSpan span = DLogContextHolder.rootSpan("browser-verification")) {
        span.setUser("e2e-user");
        traceId = span.getTraceId();
        LogManager.getLogger(loggerName).info("e2e-logged-event-marker-" + traceId);
        LogManager.getLogger(loggerName)
            .error(
                "e2e-logged-exception-marker-" + traceId,
                new IllegalStateException("e2e-exception-message-" + traceId));
      }

      waitFor(
          () ->
              jdbcTemplate.queryForObject(
                      "select count(*) from spans where id = ?", Integer.class, traceId)
                  > 0,
          Duration.ofSeconds(15),
          "The server did not persist the Log4j event");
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
      configuration.removeLogger(loggerName);
      configuration.getAppenders().remove("DLogE2E");
      loggerContext.updateLoggers();
      appender.stop();
    }
  }

  private Path createNettyConfig(int port) throws IOException {
    Path targetDirectory = Path.of("target");
    Files.createDirectories(targetDirectory);
    Path config = Files.createTempFile(targetDirectory, "dlog-e2e-netty-", ".json");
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

  private record RunningDLog(
      ConfigurableApplicationContext context, JdbcTemplate jdbcTemplate, int port)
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
}
