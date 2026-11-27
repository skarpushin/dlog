package org.dlog.resilience;

/**
 * Command-line parameters for a verification run, with sensible defaults.
 *
 * <p>Arguments are accepted as {@code --key value} or {@code --key=value}. See
 * {@link GeneratorConfig#usage()} for the full list of supported keys. Verification connects to the
 * DLog Web UI (not the Netty inbound
 * server): it logs into the Web UI with {@code --user}/{@code --password} and fetches every trace
 * listed in the reference file through the Web UI's JSON API.
 */
public class VerifyConfig {
  private String url = "http://localhost:8080";
  private String user = "admin";
  private String password = "pwd1";
  private String input = "./dlog-resilience-reference.jsonl";
  private int threads = 4;
  private int connectTimeoutSeconds = 30;

  /** Parses CLI arguments of the form {@code --key value} or {@code --key=value}. */
  public static VerifyConfig parse(String[] args) {
    VerifyConfig config = new VerifyConfig();
    int i = 0;
    while (i < args.length) {
      String arg = args[i];
      if (!arg.startsWith("--")) {
        throw new IllegalArgumentException("Unexpected argument: " + arg);
      }
      String key;
      String value;
      int equalsIndex = arg.indexOf('=');
      if (equalsIndex >= 0) {
        key = arg.substring(2, equalsIndex);
        value = arg.substring(equalsIndex + 1);
      } else {
        key = arg.substring(2);
        if (i + 1 >= args.length) {
          throw new IllegalArgumentException("Missing value for --" + key);
        }
        value = args[++i];
      }
      config.apply(key, value);
      i++;
    }
    return config;
  }

  private void apply(String key, String value) {
    switch (key) {
      case "url":
        url = value;
        break;
      case "user":
        user = value;
        break;
      case "password":
        password = value;
        break;
      case "input":
        input = value;
        break;
      case "threads":
        threads = parseInt(key, value);
        break;
      case "connect-timeout-seconds":
        connectTimeoutSeconds = parseInt(key, value);
        break;
      default:
        throw new IllegalArgumentException("Unknown parameter: --" + key);
    }
  }

  private static int parseInt(String key, String value) {
    try {
      return Integer.parseInt(value);
    } catch (NumberFormatException e) {
      throw new IllegalArgumentException("Invalid integer for --" + key + ": " + value);
    }
  }

  /** Verifies that the current combination of values is usable for a run. */
  public void validate() {
    requireNonBlank("url", url);
    requireNonBlank("user", user);
    requireNonBlank("password", password);
    requireNonBlank("input", input);
    check("--threads must be >= 1", threads >= 1);
    check("--connect-timeout-seconds must be >= 1", connectTimeoutSeconds >= 1);
  }

  private static void requireNonBlank(String key, String value) {
    check("--" + key + " must not be blank", value != null && !value.isBlank());
  }

  private static void check(String message, boolean condition) {
    if (!condition) {
      throw new IllegalArgumentException(message);
    }
  }

  /** Returns the Web UI base URL without a trailing slash. */
  public String getBaseUrl() {
    String trimmed = url.trim();
    while (trimmed.endsWith("/")) {
      trimmed = trimmed.substring(0, trimmed.length() - 1);
    }
    return trimmed;
  }

  public String getUrl() {
    return url;
  }

  public void setUrl(String url) {
    this.url = url;
  }

  public String getUser() {
    return user;
  }

  public void setUser(String user) {
    this.user = user;
  }

  public String getPassword() {
    return password;
  }

  public void setPassword(String password) {
    this.password = password;
  }

  public String getInput() {
    return input;
  }

  public void setInput(String input) {
    this.input = input;
  }

  public int getThreads() {
    return threads;
  }

  public void setThreads(int threads) {
    this.threads = threads;
  }

  public int getConnectTimeoutSeconds() {
    return connectTimeoutSeconds;
  }

  public void setConnectTimeoutSeconds(int connectTimeoutSeconds) {
    this.connectTimeoutSeconds = connectTimeoutSeconds;
  }
}
