package org.dlog.resilience;

import java.security.SecureRandom;

/**
 * Command-line parameters for a {@code throughput} run, with sensible defaults.
 *
 * <p>A throughput run submits traces at a controlled pace and continuously adjusts that pace to
 * find the maximum event rate the end-to-end pipeline can absorb without discarding events. See
 * {@link GeneratorConfig#usage()} for the full list of supported keys.
 */
public class ThroughputConfig {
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

  /** Parses CLI arguments of the form {@code --key value} or {@code --key=value}. */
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
      config.apply(key, value);
      i++;
    }
    return config;
  }

  private void apply(String key, String value) {
    switch (key) {
      case "host":
        host = value;
        break;
      case "port":
        port = (int) parseLong(key, value);
        break;
      case "user":
        user = value;
        break;
      case "password":
        password = value;
        break;
      case "threads":
        threads = (int) parseLong(key, value);
        break;
      case "duration-hours":
        durationHours = parseDouble(key, value);
        break;
      case "traces":
        traces = (int) parseLong(key, value);
        break;
      case "max-events":
        maxEvents = (int) parseLong(key, value);
        break;
      case "max-message-bytes":
        maxMessageBytes = (int) parseLong(key, value);
        break;
      case "exception-rate":
        exceptionRate = parseDouble(key, value);
        break;
      case "connect-timeout-seconds":
        connectTimeoutSeconds = (int) parseLong(key, value);
        break;
      case "output":
        output = value;
        break;
      case "seed":
        seed = parseLong(key, value);
        seedExplicit = true;
        break;
      case "start-rate-eps":
        startRateEps = parseDouble(key, value);
        break;
      case "min-rate-eps":
        minRateEps = parseDouble(key, value);
        break;
      case "adjust-interval-seconds":
        adjustIntervalSeconds = (int) parseLong(key, value);
        break;
      default:
        throw new IllegalArgumentException("Unknown parameter: --" + key);
    }
  }

  private static long parseLong(String key, String value) {
    try {
      return Long.parseLong(value);
    } catch (NumberFormatException e) {
      throw new IllegalArgumentException("Invalid number for --" + key + ": " + value);
    }
  }

  private static double parseDouble(String key, String value) {
    try {
      return Double.parseDouble(value);
    } catch (NumberFormatException e) {
      throw new IllegalArgumentException("Invalid number for --" + key + ": " + value);
    }
  }

  /** Verifies that the current combination of values is usable for a run. */
  public void validate() {
    requireNonBlank("host", host);
    requireNonBlank("user", user);
    requireNonBlank("password", password);
    requireNonBlank("output", output);
    check("--port must be in range 1..65535", port >= 1 && port <= 65535);
    check("--threads must be >= 1", threads >= 1);
    check("--traces must be >= 0 (0 means unbounded)", traces >= 0);
    check("--max-events must be >= 1", maxEvents >= 1);
    check("--max-message-bytes must be >= 1", maxMessageBytes >= 1);
    check(
        "--exception-rate must be in range 0.0..1.0", exceptionRate >= 0.0 && exceptionRate <= 1.0);
    check("--connect-timeout-seconds must be >= 1", connectTimeoutSeconds >= 1);
    check("--start-rate-eps must be > 0", startRateEps > 0);
    check("--min-rate-eps must be > 0", minRateEps > 0);
    check("--start-rate-eps must be >= --min-rate-eps", startRateEps >= minRateEps);
    check("--adjust-interval-seconds must be >= 1", adjustIntervalSeconds >= 1);
  }

  private static void requireNonBlank(String key, String value) {
    check("--" + key + " must not be blank", value != null && !value.isBlank());
  }

  private static void check(String message, boolean condition) {
    if (!condition) {
      throw new IllegalArgumentException(message);
    }
  }

  /**
   * Returns the seed to use for this run: the explicit {@code --seed} value or a fresh random one.
   * The resolved seed is recorded in the reference file header, so passing it via {@code --seed}
   * reproduces the same generated data.
   */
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
