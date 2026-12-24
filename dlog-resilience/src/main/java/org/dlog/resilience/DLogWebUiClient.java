package org.dlog.resilience;

import com.google.gson.Gson;
import com.google.gson.JsonSyntaxException;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.CookieManager;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.dlog.shared.dto.LogEventData;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.DefaultResponseErrorHandler;
import org.springframework.web.client.RequestCallback;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.ResponseExtractor;
import org.springframework.web.client.RestTemplate;

/**
 * Performs the form-based login against the DLog Web UI and streams trace events through its JSON
 * API {@code GET /api/traces/{traceId}/logs}, which returns newline-delimited JSON with one {@link
 * LogEventData} object per line.
 *
 * <p>Login follows the exact flow of the Web UI: GET {@code /login} to obtain the session cookie
 * and the {@code _csrf} token hidden in the form, then POST {@code /login} with the credentials. A
 * redirect back to {@code /login?error} means the server rejected the credentials. Events are
 * streamed line by line (never buffered as a whole), so traces of any size are fetched with flat
 * memory use. One client instance shares one session between all worker threads: the {@link
 * RestTemplate} is shared, and the session cookie is kept by the cookie store of the HTTP client
 * below it, which is synchronized.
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

  private final RestTemplate restTemplate;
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
    HttpClient httpClient =
        HttpClient.newBuilder()
            // The cookie store keeps the session cookie between the login and the fetches
            .cookieHandler(new CookieManager())
            .connectTimeout(Duration.ofSeconds(connectTimeoutSeconds))
            // redirects are not followed so that a redirect to the login page can be detected
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();
    this.restTemplate = new RestTemplate(new JdkClientHttpRequestFactory(httpClient));
    // Every answer is judged by its status here, so a status must not become an exception
    this.restTemplate.setErrorHandler(
        new DefaultResponseErrorHandler() {
          @Override
          public boolean hasError(ClientHttpResponse response) {
            return false;
          }
        });
  }

  @Override
  public void login() throws IOException, InterruptedException {
    String csrfToken = extractCsrfToken(fetchLoginPage());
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
    String location = submitLoginForm(form);
    if (isLoginErrorRedirect(location)) {
      throw new DLogAuthenticationException(
          "The server rejected credentials for user '" + user + "'");
    }
    // Follow the success redirect (to "/" or the saved request) to complete the login flow
    followRedirect(location);
  }

  /**
   * Fetches the events of one trace. A failure is reported through the returned result, with its
   * reason, and not printed: the verify summary counts such results and shows samples of them, and
   * a server which cannot be reached fails every trace of the run.
   */
  @Override
  public TraceFetchResult fetchTraceEvents(String traceId, Consumer<String> messageConsumer) {
    try {
      return send(
          HttpMethod.GET,
          traceLogsUri(traceId),
          null,
          response -> readEventsAnswer(response, traceId, messageConsumer));
    } catch (JsonSyntaxException e) {
      return fetchResult(TraceFetchResult.Status.ERROR, "Malformed JSON line: " + e.getMessage());
    } catch (IOException e) {
      return fetchResult(TraceFetchResult.Status.ERROR, messageOf(e));
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return fetchResult(TraceFetchResult.Status.ERROR, "Interrupted");
    }
  }

  /** Fetches the login page and returns its HTML. */
  private String fetchLoginPage() throws IOException, InterruptedException {
    return send(
        HttpMethod.GET,
        baseUri.resolve("/login"),
        null,
        response -> {
          if (response.getStatusCode().value() != 200) {
            throw new IOException(
                "GET /login returned unexpected HTTP " + response.getStatusCode().value());
          }
          return new String(response.getBody().readAllBytes(), StandardCharsets.UTF_8);
        });
  }

  /** Submits the login form and returns the location the server redirects to. */
  private String submitLoginForm(String form) throws IOException, InterruptedException {
    return send(
        HttpMethod.POST,
        baseUri.resolve("/login"),
        request -> {
          request.getHeaders().setContentType(MediaType.APPLICATION_FORM_URLENCODED);
          request.getBody().write(form.getBytes(StandardCharsets.UTF_8));
        },
        response -> {
          int status = response.getStatusCode().value();
          if (status != 302) {
            throw new IOException("POST /login returned unexpected HTTP " + status);
          }
          return response.getHeaders().getFirst(HttpHeaders.LOCATION);
        });
  }

  private void followRedirect(String location) throws IOException, InterruptedException {
    if (location == null || location.isBlank()) {
      return;
    }
    send(HttpMethod.GET, baseUri.resolve(location), null, response -> null);
  }

  /**
   * Reads the answer of the events API: the events of a known trace are streamed line by line to
   * the consumer, and any other status becomes the result of the fetch.
   */
  private TraceFetchResult readEventsAnswer(
      ClientHttpResponse response, String traceId, Consumer<String> messageConsumer)
      throws IOException {
    int status = response.getStatusCode().value();
    String location = response.getHeaders().getFirst(HttpHeaders.LOCATION);
    if (status == 404) {
      return fetchResult(TraceFetchResult.Status.NOT_FOUND, null);
    }
    if (isLoginRedirect(status, location)) {
      return fetchResult(
          TraceFetchResult.Status.ERROR,
          "Session is not authenticated (redirected to the login page)");
    }
    if (status != 200) {
      return fetchResult(TraceFetchResult.Status.ERROR, "HTTP " + status);
    }

    try (BufferedReader reader = eventsReader(response)) {
      String line;
      while ((line = reader.readLine()) != null) {
        consumeMessage(line, messageConsumer);
      }
    }
    return fetchResult(TraceFetchResult.Status.FOUND, null);
  }

  /** Wraps the body of the answer so that it can be read line by line. */
  private static BufferedReader eventsReader(ClientHttpResponse response) throws IOException {
    return new BufferedReader(new InputStreamReader(response.getBody(), StandardCharsets.UTF_8));
  }

  /**
   * Sends the request and returns what the extractor builds from the answer. The template reports
   * an I/O problem and an interruption as {@link ResourceAccessException}; they are reported as
   * {@link IOException} and {@link InterruptedException} again.
   */
  private <T> T send(
      HttpMethod method, URI uri, RequestCallback request, ResponseExtractor<T> extractor)
      throws IOException, InterruptedException {
    try {
      return restTemplate.execute(uri, method, request, extractor);
    } catch (ResourceAccessException e) {
      throw communicationProblem(e);
    }
  }

  private static IOException communicationProblem(ResourceAccessException e)
      throws InterruptedException {
    if (Thread.currentThread().isInterrupted()) {
      throw new InterruptedException("Interrupted while waiting for the DLog Web UI");
    }
    Throwable cause = e.getCause() != null ? e.getCause() : e;
    return cause instanceof IOException ioException
        ? ioException
        : new IOException(e.getMessage(), cause);
  }

  /** Builds the result of one fetch. */
  private static TraceFetchResult fetchResult(TraceFetchResult.Status status, String errorMessage) {
    return new TraceFetchResult.Builder().status(status).errorMessage(errorMessage).build();
  }

  private static String messageOf(IOException e) {
    return e.getMessage() != null ? e.getMessage() : e.getClass().getName();
  }

  /** URL of the JSON API that streams the events of the trace. */
  private URI traceLogsUri(String traceId) {
    return baseUri.resolve("/api/traces/" + encode(traceId) + "/logs");
  }

  /** Passes the message of one stored event line to the consumer; blank lines carry no event. */
  private void consumeMessage(String line, Consumer<String> messageConsumer) {
    if (line.isBlank()) {
      return;
    }
    LogEventData event = gson.fromJson(line, LogEventData.class);
    messageConsumer.accept(event == null ? null : event.getMessage());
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
    return location != null
        && (location.contains("/login?error") || location.startsWith("login?error"));
  }

  private static boolean isLoginRedirect(int status, String location) {
    return status == 302
        && location != null
        && (isLoginErrorRedirect(location) || location.contains("/login"));
  }

  private static String encode(String value) {
    return URLEncoder.encode(value, StandardCharsets.UTF_8);
  }
}
