package org.dlog.resilience;

import java.security.SecureRandom;

/**
 * Holds the command-line parameters for a {@code throughput} run and provides sensible defaults.
 *
 * <p>A throughput run submits traces at a controlled pace and continuously adjusts that pace to
 * find the maximum event rate the end-to-end pipeline can absorb without discarding events. The
 * full list of supported keys appears in {@link GeneratorConfig#usage()}.
 */
public class ThroughputConfig {

  /**
   * Command-line parameter of a throughput run; the key is how the parameter is written after the
   * dashes.
   */
  private enum Parameter {
    HOST("host"),
    PORT("port"),
    USER("user"),
    PASSWORD("password"),
    THREADS("threads"),
    DURATION_HOURS("duration-hours"),
    TRACES("traces"),
    MAX_EVENTS("max-events"),
    MAX_MESSAGE_BYTES("max-message-bytes"),
    EXCEPTION_RATE("exception-rate"),
    CONNECT_TIMEOUT_SECONDS("connect-timeout-seconds"),
    OUTPUT("output"),
    SEED("seed"),
    START_RATE_EPS("start-rate-eps"),
    MIN_RATE_EPS("min-rate-eps"),
    ADJUST_INTERVAL_SECONDS("adjust-interval-seconds");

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

  private String host = "localhost";
  private int port = 4223;
  private String user = "client";
  private String password = "123";
  private int threads = 4;
  private double durationHours = 1.0d;
  private int traces = 0;
  private int maxEvents = 200;
  private int maxMessageBytes = 16384;
  private double exceptionRate = 0.3d;
  private int connectTimeoutSeconds = 30;
  private String output = "./dlog-throughput-reference.jsonl";
  private long seed;
  private boolean seedExplicit;
  private double startRateEps = 1000;
  private double minRateEps = 50;
  private int adjustIntervalSeconds = 2;

  /** Parses CLI arguments the same way as {@link GeneratorConfig#parse}. */
  public static ThroughputConfig parse(String[] args) {
    ThroughputConfig config = new ThroughputConfig();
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
      case HOST:
        host = value;
        break;
      case PORT:
        port = (int) parseLong(parameter, value);
        break;
      case USER:
        user = value;
        break;
      case PASSWORD:
        password = value;
        break;
      case THREADS:
        threads = (int) parseLong(parameter, value);
        break;
      case DURATION_HOURS:
        durationHours = parseDouble(parameter, value);
        break;
      case TRACES:
        traces = (int) parseLong(parameter, value);
        break;
      case MAX_EVENTS:
        maxEvents = (int) parseLong(parameter, value);
        break;
      case MAX_MESSAGE_BYTES:
        maxMessageBytes = (int) parseLong(parameter, value);
        break;
      case EXCEPTION_RATE:
        exceptionRate = parseDouble(parameter, value);
        break;
      case CONNECT_TIMEOUT_SECONDS:
        connectTimeoutSeconds = (int) parseLong(parameter, value);
        break;
      case OUTPUT:
        output = value;
        break;
      case SEED:
        seed = parseLong(parameter, value);
        seedExplicit = true;
        break;
      case START_RATE_EPS:
        startRateEps = parseDouble(parameter, value);
        break;
      case MIN_RATE_EPS:
        minRateEps = parseDouble(parameter, value);
        break;
      case ADJUST_INTERVAL_SECONDS:
        adjustIntervalSeconds = (int) parseLong(parameter, value);
        break;
      default:
        throw new IllegalStateException("Unexpected parameter: " + parameter);
    }
  }

  private static long parseLong(Parameter parameter, String value) {
    try {
      return Long.parseLong(value);
    } catch (NumberFormatException e) {
      throw new IllegalArgumentException("Invalid number for --" + parameter.key + ": " + value, e);
    }
  }

  private static double parseDouble(Parameter parameter, String value) {
    try {
      return Double.parseDouble(value);
    } catch (NumberFormatException e) {
      throw new IllegalArgumentException("Invalid number for --" + parameter.key + ": " + value, e);
    }
  }

  /**
   * Verifies that the current combination of values is usable for a run and checks the same limits
   * as {@link GeneratorConfig#validate} plus the throughput-specific rate parameters.
   */
  public void validate() {
    requireNonBlank("host", host);
    requireNonBlank("user", user);
    requireNonBlank("password", password);
    requireNonBlank("output", output);
    requireTrue("--port must be in range 1..65535", port >= 1 && port <= 65535);
    requireTrue("--threads must be >= 1", threads >= 1);
    requireTrue("--traces must be >= 0 (0 means unbounded)", traces >= 0);
    requireTrue("--max-events must be >= 1", maxEvents >= 1);
    requireTrue("--max-message-bytes must be >= 1", maxMessageBytes >= 1);
    requireTrue(
        "--exception-rate must be in range 0.0..1.0", exceptionRate >= 0.0 && exceptionRate <= 1.0);
    requireTrue("--connect-timeout-seconds must be >= 1", connectTimeoutSeconds >= 1);
    requireTrue("--start-rate-eps must be > 0", startRateEps > 0);
    requireTrue("--min-rate-eps must be > 0", minRateEps > 0);
    requireTrue("--start-rate-eps must be >= --min-rate-eps", startRateEps >= minRateEps);
    requireTrue("--adjust-interval-seconds must be >= 1", adjustIntervalSeconds >= 1);
  }

  private static void requireNonBlank(String key, String value) {
    requireTrue("--" + key + " must not be blank", value != null && !value.isBlank());
  }

  private static void requireTrue(String message, boolean condition) {
    if (!condition) {
      throw new IllegalArgumentException(message);
    }
  }

  /** Resolves the seed the same way as {@link GeneratorConfig#resolveSeed}. */
  public long resolveSeed() {
    if (seedExplicit) {
      return seed;
    }
    return new SecureRandom().nextLong();
  }

  public String getHost() {
    return host;
  }

  public int getPort() {
    return port;
  }

  public String getUser() {
    return user;
  }

  public String getPassword() {
    return password;
  }

  public int getThreads() {
    return threads;
  }

  public double getDurationHours() {
    return durationHours;
  }

  public int getTraces() {
    return traces;
  }

  public int getMaxEvents() {
    return maxEvents;
  }

  public int getMaxMessageBytes() {
    return maxMessageBytes;
  }

  public double getExceptionRate() {
    return exceptionRate;
  }

  public int getConnectTimeoutSeconds() {
    return connectTimeoutSeconds;
  }

  public String getOutput() {
    return output;
  }

  public double getStartRateEps() {
    return startRateEps;
  }

  public double getMinRateEps() {
    return minRateEps;
  }

  public int getAdjustIntervalSeconds() {
    return adjustIntervalSeconds;
  }
}
