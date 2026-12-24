package org.dlog.resilience;

/**
 * Holds the command-line parameters for a verification run and provides sensible defaults.
 *
 * <p>Arguments are accepted as {@code --key value} or {@code --key=value}. The full list of
 * supported keys appears in {@link GeneratorConfig#usage()}. Verification connects to the DLog Web
 * UI, not the Netty inbound server; see {@link VerifyRunner}.
 */
public class VerifyConfig {

  /**
   * Command-line parameter of a verification run; the key is how the parameter is written after the
   * dashes.
   */
  private enum Parameter {
    URL("url"),
    USER("user"),
    PASSWORD("password"),
    INPUT("input"),
    THREADS("threads"),
    CONNECT_TIMEOUT_SECONDS("connect-timeout-seconds");

    private final String key;

    Parameter(String key) {
      this.key = key;
    }

    /**
     * @return the parameter written that way after the dashes, or {@code null} when there is none
     */
    static Parameter fromKey(String key) {
      for (Parameter parameter : values()) {
        if (parameter.key.equals(key)) {
          return parameter;
        }
      }
      return null;
    }
  }

  private String url = "http://localhost:8080";
  private String user = "admin";
  private String password = "pwd1";
  private String input = "./dlog-resilience-reference.jsonl";
  private int threads = 4;
  private int connectTimeoutSeconds = 30;

  /** Parses CLI arguments the same way as {@link GeneratorConfig#parse}. */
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
      Parameter parameter = Parameter.fromKey(key);
      if (parameter == null) {
        throw new IllegalArgumentException("Unknown parameter: --" + key);
      }
      config.apply(parameter, value);
      i++;
    }
    return config;
  }

  private void apply(Parameter parameter, String value) {
    switch (parameter) {
      case URL:
        url = value;
        break;
      case USER:
        user = value;
        break;
      case PASSWORD:
        password = value;
        break;
      case INPUT:
        input = value;
        break;
      case THREADS:
        threads = parseInt(parameter, value);
        break;
      case CONNECT_TIMEOUT_SECONDS:
        connectTimeoutSeconds = parseInt(parameter, value);
        break;
      default:
        throw new IllegalStateException("Unexpected parameter: " + parameter);
    }
  }

  private static int parseInt(Parameter parameter, String value) {
    try {
      return Integer.parseInt(value);
    } catch (NumberFormatException e) {
      throw new IllegalArgumentException(
          "Invalid integer for --" + parameter.key + ": " + value, e);
    }
  }

  /**
   * Verifies that the current combination of values is usable for a run, checking the same limits
   * as {@link GeneratorConfig#validate}.
   */
  public void validate() {
    requireNonBlank("url", url);
    requireNonBlank("user", user);
    requireNonBlank("password", password);
    requireNonBlank("input", input);
    requireTrue("--threads must be >= 1", threads >= 1);
    requireTrue("--connect-timeout-seconds must be >= 1", connectTimeoutSeconds >= 1);
  }

  private static void requireNonBlank(String key, String value) {
    requireTrue("--" + key + " must not be blank", value != null && !value.isBlank());
  }

  private static void requireTrue(String message, boolean condition) {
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
