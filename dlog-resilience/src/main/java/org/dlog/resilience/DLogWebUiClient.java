package org.dlog.resilience;

import com.google.gson.Gson;
import com.google.gson.JsonSyntaxException;
import java.io.IOException;
import java.net.CookieHandler;
import java.net.CookieManager;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.dlog.shared.dto.LogEventData;

/**
 * HTTP client for the DLog Web UI: performs the form-based login and streams trace events through
 * the JSON API {@code GET /api/trace/{traceId}/logs}, which returns newline-delimited JSON with one
 * {@link LogEventData} object per line.
 *
 * <p>Login follows the exact flow of the Web UI: GET {@code /login} to obtain the session cookie
 * and the {@code _csrf} token hidden in the form, then POST {@code /login} with the credentials. A
 * redirect back to {@code /login?error} means the server rejected the credentials. Events are
 * streamed line by line (never buffered as a whole), so traces of any size are fetched with flat
 * memory use. One client instance shares one session between all worker threads: {@link HttpClient}
 * is immutable and the cookie store is synchronized.
 */
public class DLogWebUiClient implements TraceLogFetcher {
  /**
   * Matches the hidden CSRF input of the login form regardless of attribute order; both attribute
   * quoting styles are accepted.
   */
  private static final Pattern CSRF_INPUT_PATTERN =
      Pattern.compile("<input\\s[^>]*name\\s*=\\s*[\"']_csrf[\"'][^>]*>", Pattern.CASE_INSENSITIVE);

  private static final Pattern VALUE_ATTRIBUTE_PATTERN =
      Pattern.compile("value\\s*=\\s*[\"']([^\"']*)[\"']", Pattern.CASE_INSENSITIVE);

  private final HttpClient http;
  private final URI baseUri;
  private final String user;
  private final String password;
  private final Gson gson = new Gson();

  public DLogWebUiClient(VerifyConfig config) {
    this(
        config.getBaseUrl(),
        config.getUser(),
        config.getPassword(),
        config.getConnectTimeoutSeconds());
  }

  public DLogWebUiClient(String baseUrl, String user, String password, int connectTimeoutSeconds) {
    this.baseUri = URI.create(baseUrl);
    this.user = user;
    this.password = password;
    CookieHandler cookieHandler = new CookieManager();
    this.http =
        HttpClient.newBuilder()
            .cookieHandler(cookieHandler)
            .connectTimeout(Duration.ofSeconds(connectTimeoutSeconds))
            // redirects are followed manually so that a redirect to /login?error can be detected
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();
  }

  @Override
  public void login() throws IOException, InterruptedException {
    HttpResponse<String> loginPage =
        http.send(
            HttpRequest.newBuilder(baseUri.resolve("/login")).GET().build(),
            HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    if (loginPage.statusCode() != 200) {
      throw new IOException("GET /login returned unexpected HTTP " + loginPage.statusCode());
    }
    String csrfToken = extractCsrfToken(loginPage.body());
    if (csrfToken == null) {
      throw new IOException("Login page does not contain a _csrf token");
    }

    String form =
        "username="
            + encode(user)
            + "&password="
            + encode(password)
            + "&_csrf="
            + encode(csrfToken);
    HttpResponse<Void> loginResponse =
        http.send(
            HttpRequest.newBuilder(baseUri.resolve("/login"))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form, StandardCharsets.UTF_8))
                .build(),
            HttpResponse.BodyHandlers.discarding());

    if (loginResponse.statusCode() != 302) {
      throw new IOException("POST /login returned unexpected HTTP " + loginResponse.statusCode());
    }
    String location = loginResponse.headers().firstValue("Location").orElse("");
    if (isLoginErrorRedirect(location)) {
      throw new DLogAuthenticationException(
          "The server rejected credentials for user '" + user + "'");
    }
    // Follow the success redirect (to "/" or the saved request) to complete the login flow
    follow(location);
  }

  @Override
  public TraceFetchResult fetchTraceEvents(String traceId, Consumer<String> messageConsumer) {
    try {
      HttpResponse<Stream<String>> response =
          http.send(
              HttpRequest.newBuilder(baseUri.resolve("/api/trace/" + encode(traceId) + "/logs"))
                  .GET()
                  .build(),
              HttpResponse.BodyHandlers.ofLines());

      int status = response.statusCode();
      if (status == 404) {
        return TraceFetchResult.notFound();
      }
      if (isLoginRedirect(response)) {
        return TraceFetchResult.error(
            "Session is not authenticated (redirected to the login page)");
      }
      if (status != 200) {
        return TraceFetchResult.error("HTTP " + status);
      }

      try (Stream<String> lines = response.body()) {
        lines.forEach(
            line -> {
              if (line.isBlank()) {
                return;
              }
              LogEventData event = gson.fromJson(line, LogEventData.class);
              messageConsumer.accept(event == null ? null : event.getMessage());
            });
      }
      return TraceFetchResult.found();
    } catch (JsonSyntaxException e) {
      return TraceFetchResult.error("Malformed JSON line: " + e.getMessage());
    } catch (IOException e) {
      return TraceFetchResult.error(
          e.getMessage() != null ? e.getMessage() : e.getClass().getName());
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return TraceFetchResult.error("Interrupted");
    }
  }

  private static String extractCsrfToken(String loginPageHtml) {
    Matcher inputMatcher = CSRF_INPUT_PATTERN.matcher(loginPageHtml);
    while (inputMatcher.find()) {
      Matcher valueMatcher = VALUE_ATTRIBUTE_PATTERN.matcher(inputMatcher.group());
      if (valueMatcher.find()) {
        return valueMatcher.group(1);
      }
    }
    return null;
  }

  private static boolean isLoginErrorRedirect(String location) {
    return location.contains("/login?error") || location.startsWith("login?error");
  }

  private boolean isLoginRedirect(HttpResponse<?> response) {
    if (response.statusCode() != 302) {
      return false;
    }
    return isLoginErrorRedirect(response.headers().firstValue("Location").orElse(""))
        || response.headers().firstValue("Location").orElse("").contains("/login");
  }

  private void follow(String location) throws IOException, InterruptedException {
    if (location == null || location.isBlank()) {
      return;
    }
    http.send(
        HttpRequest.newBuilder(baseUri.resolve(location)).GET().build(),
        HttpResponse.BodyHandlers.discarding());
  }

  private static String encode(String value) {
    return URLEncoder.encode(value, StandardCharsets.UTF_8);
  }
}
