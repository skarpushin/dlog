package org.dlog.resilience;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.Gson;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import org.dlog.shared.dto.LogEventData;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Tests the Web UI client against a stub HTTP server that mimics the DLog Web UI. */
class DLogWebUiClientTest {
  private static final String CSRF_TOKEN = "csrf-token-1";
  private static final String SESSION_COOKIE = "JSESSIONID=session-42";

  HttpServer server;
  String baseUrl;
  final Map<String, String> storedTraces = new ConcurrentHashMap<>();
  volatile String validPassword = "pwd1";
  volatile String csrfMarkup =
      "<input name=\"_csrf\" type=\"hidden\" value=\"" + CSRF_TOKEN + "\"/>";
  final AtomicReference<String> lastLoginFormPost = new AtomicReference<>();
  final AtomicReference<String> lastDataCookieHeader = new AtomicReference<>();
  volatile int dataStatusOverride = 0;

  @BeforeEach
  void startStubServer() throws IOException {
    server = HttpServer.create(new InetSocketAddress(0), 0);
    server.createContext("/login", this::handleLogin);
    server.createContext("/api", this::handleData);
    server.createContext("/", this::handleIndex);
    server.start();
    baseUrl = "http://localhost:" + server.getAddress().getPort();
  }

  @AfterEach
  void stopStubServer() {
    server.stop(0);
  }

  private DLogWebUiClient newClient() {
    return new DLogWebUiClient(baseUrl, "admin", "pwd1", 5);
  }

  @Test
  void loginSendsFormCredentialsAndSessionIsReusedForFetches() throws Exception {
    Gson gson = new Gson();
    LogEventData first = new LogEventData();
    first.setTraceId("t1");
    first.setMessage("hello");
    LogEventData second = new LogEventData();
    second.setTraceId("t1");
    second.setMessage("привет");
    storedTraces.put("t1", gson.toJson(first) + "\n" + gson.toJson(second) + "\n");

    DLogWebUiClient client = newClient();
    client.login();

    assertEquals("username=admin&password=pwd1&_csrf=" + CSRF_TOKEN, lastLoginFormPost.get());

    List<String> messages = new ArrayList<>();
    TraceFetchResult result = client.fetchTraceEvents("t1", messages::add);

    assertEquals(TraceFetchResult.Status.FOUND, result.getStatus());
    assertEquals(List.of("hello", "привет"), messages);
    // the session cookie issued by login must be sent on data requests
    assertNotNull(lastDataCookieHeader.get());
    assertTrue(lastDataCookieHeader.get().contains(SESSION_COOKIE));
  }

  @Test
  void loginFormIsParsedWithAttributeOrderVariations() throws Exception {
    // value attribute before the name attribute - the parser must not depend on the order
    csrfMarkup = "<input value=\"" + CSRF_TOKEN + "\" type=\"hidden\" name=\"_csrf\"/>";

    DLogWebUiClient client = newClient();
    client.login();

    assertTrue(lastLoginFormPost.get().endsWith("&_csrf=" + CSRF_TOKEN));
  }

  @Test
  void wrongPasswordIsReportedAsAuthenticationFailure() {
    validPassword = "something-else";

    DLogWebUiClient client = newClient();
    DLogAuthenticationException e = assertThrows(DLogAuthenticationException.class, client::login);

    assertTrue(e.getMessage().contains("rejected credentials"));
    assertEquals("username=admin&password=pwd1&_csrf=" + CSRF_TOKEN, lastLoginFormPost.get());
  }

  @Test
  void loginPageWithoutCsrfTokenFailsWithClearError() {
    csrfMarkup = "";

    DLogWebUiClient client = newClient();
    IOException e = assertThrows(IOException.class, client::login);

    assertTrue(e.getMessage().contains("_csrf"));
  }

  @Test
  void unknownTraceIsReportedAsNotFound() throws Exception {
    DLogWebUiClient client = newClient();
    client.login();

    TraceFetchResult result = client.fetchTraceEvents("missing", message -> {});

    assertEquals(TraceFetchResult.Status.NOT_FOUND, result.getStatus());
  }

  @Test
  void unauthenticatedFetchIsReportedAsError() {
    // no login: the server redirects data requests to the login page
    storedTraces.put("t1", "{}");

    TraceFetchResult result = newClient().fetchTraceEvents("t1", message -> {});

    assertEquals(TraceFetchResult.Status.ERROR, result.getStatus());
    assertTrue(result.getErrorMessage().contains("not authenticated"));
  }

  @Test
  void unexpectedHttpStatusIsReportedAsError() {
    dataStatusOverride = 503;

    TraceFetchResult result = newClient().fetchTraceEvents("t1", message -> {});

    assertEquals(TraceFetchResult.Status.ERROR, result.getStatus());
    assertTrue(result.getErrorMessage().contains("503"));
  }

  @Test
  void malformedJsonLineIsReportedAsError() throws Exception {
    DLogWebUiClient client = newClient();
    client.login();
    storedTraces.put("t1", "not json at all");

    TraceFetchResult result = client.fetchTraceEvents("t1", message -> {});

    assertEquals(TraceFetchResult.Status.ERROR, result.getStatus());
    assertTrue(result.getErrorMessage().contains("Malformed JSON line"));
  }

  // --- stub server handlers -----------------------------------------------------------

  private void handleLogin(HttpExchange exchange) throws IOException {
    if ("GET".equals(exchange.getRequestMethod())) {
      respond(exchange, 200, "text/html", loginPage());
      return;
    }
    lastLoginFormPost.set(readBody(exchange));
    Map<String, String> form = parseForm(lastLoginFormPost.get());
    if (!validPassword.equals(form.get("password"))) {
      respondRedirect(exchange, "/login?error");
      return;
    }
    exchange.getResponseHeaders().add("Set-Cookie", SESSION_COOKIE);
    respondRedirect(exchange, "/");
  }

  private String loginPage() {
    return "<!DOCTYPE html><html><head><title>Login</title></head><body>"
        + "<form action=\"/login\" method=\"post\">"
        + csrfMarkup
        + "<input type=\"text\" name=\"username\"/>"
        + "<input type=\"password\" name=\"password\"/>"
        + "</form></body></html>";
  }

  private void handleIndex(HttpExchange exchange) throws IOException {
    respond(exchange, 200, "text/html", "<html>index</html>");
  }

  private void handleData(HttpExchange exchange) throws IOException {
    lastDataCookieHeader.set(exchange.getRequestHeaders().getFirst("Cookie"));
    String path = exchange.getRequestURI().getPath();
    // path: /api/traces/{traceId}/logs
    String traceId =
        URLDecoder.decode(
            path.substring("/api/traces/".length(), path.length() - "/logs".length()),
            StandardCharsets.UTF_8);
    if (dataStatusOverride != 0) {
      respond(exchange, dataStatusOverride, "text/plain", "stub failure");
      return;
    }
    String cookie = exchange.getRequestHeaders().getFirst("Cookie");
    if (cookie == null || !cookie.contains(SESSION_COOKIE)) {
      respondRedirect(exchange, "/login");
      return;
    }
    String body = storedTraces.get(traceId);
    if (body == null) {
      respond(exchange, 404, "application/json", "{\"error\":\"Trace not found\"}");
      return;
    }
    respond(exchange, 200, "application/x-ndjson", body);
  }

  private static String readBody(HttpExchange exchange) throws IOException {
    return new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
  }

  private static Map<String, String> parseForm(String form) {
    Map<String, String> params = new ConcurrentHashMap<>();
    for (String pair : form.split("&")) {
      int equals = pair.indexOf('=');
      if (equals < 0) {
        continue;
      }
      params.put(
          URLDecoder.decode(pair.substring(0, equals), StandardCharsets.UTF_8),
          URLDecoder.decode(pair.substring(equals + 1), StandardCharsets.UTF_8));
    }
    return params;
  }

  private static void respond(HttpExchange exchange, int status, String contentType, String body)
      throws IOException {
    byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
    exchange.getResponseHeaders().set("Content-Type", contentType);
    exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
    try (OutputStream out = exchange.getResponseBody()) {
      out.write(bytes);
    }
  }

  private static void respondRedirect(HttpExchange exchange, String location) throws IOException {
    exchange.getResponseHeaders().set("Location", location);
    exchange.sendResponseHeaders(302, -1);
    exchange.close();
  }
}
