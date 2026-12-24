package org.dlog.resilience;

import java.security.SecureRandom;

/**
 * Holds the command-line parameters for a generation run and provides sensible defaults.
 *
 * <p>Arguments are accepted as {@code --key value} or {@code --key=value}. The full list of
 * supported keys appears in {@link #usage()}.
 */
public class GeneratorConfig {

  /**
   * Command-line parameter of a generation run; the key is how the parameter is written after the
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
    EVENT_DELAY_MILLIS("event-delay-millis"),
    CONNECT_TIMEOUT_SECONDS("connect-timeout-seconds"),
    OUTPUT("output"),
    SEED("seed");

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
  private int maxEvents = 20000;
  private int maxMessageBytes = 16384;
  private double exceptionRate = 0.3d;
  private int eventDelayMillis = 4;
  private int connectTimeoutSeconds = 30;
  private String output = "./dlog-resilience-reference.jsonl";
  private long seed;
  private boolean seedExplicit;

  /** Parses CLI arguments of the form {@code --key value} or {@code --key=value}. */
  public static GeneratorConfig parse(String[] args) {
    GeneratorConfig config = new GeneratorConfig();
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
        port = parseInt(parameter, value);
        break;
      case USER:
        user = value;
        break;
      case PASSWORD:
        password = value;
        break;
      case THREADS:
        threads = parseInt(parameter, value);
        break;
      case DURATION_HOURS:
        durationHours = parseDouble(parameter, value);
        break;
      case TRACES:
        traces = parseInt(parameter, value);
        break;
      case MAX_EVENTS:
        maxEvents = parseInt(parameter, value);
        break;
      case MAX_MESSAGE_BYTES:
        maxMessageBytes = parseInt(parameter, value);
        break;
      case EXCEPTION_RATE:
        exceptionRate = parseDouble(parameter, value);
        break;
      case EVENT_DELAY_MILLIS:
        eventDelayMillis = parseInt(parameter, value);
        break;
      case CONNECT_TIMEOUT_SECONDS:
        connectTimeoutSeconds = parseInt(parameter, value);
        break;
      case OUTPUT:
        output = value;
        break;
      case SEED:
        seed = parseLong(parameter, value);
        seedExplicit = true;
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

  /** Verifies that the current combination of values is usable for a run. */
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
    requireTrue("--event-delay-millis must be >= 0 (0 means full speed)", eventDelayMillis >= 0);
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

  /**
   * Returns the seed for this run, which is the explicit {@code --seed} value or a fresh random
   * one. The resolved seed is recorded in the reference file header, so passing it via {@code
   * --seed} reproduces the same generated data.
   */
  public long resolveSeed() {
    if (seedExplicit) {
      return seed;
    }
    return new SecureRandom().nextLong();
  }

  public static String usage() {
    return String.join(
        "\n",
        "Usage: java -jar dlog-resilience.jar [generate|verify|throughput] [--key value ...]",
        "",
        "Modes:",
        "  generate    Generate random traces and submit them to a DLog server (default)",
        "  verify      Compare reference data with what the DLog Web UI returns",
        "  throughput  Pace event production and auto-tune it to measure the maximum",
        "              discard-free end-to-end throughput, stopping once the ceiling is found",
        "",
        "Parameters for generate:",
        "  --host <name>                  DLog server host (default: localhost)",
        "  --port <number>                DLog Netty inbound server port (default: 4223)",
        "  --user <name>                  User for authentication (default: client)",
        "  --password <value>             Password for authentication (default: 123)",
        "  --threads <number>             Trace generation worker threads (default: 4)",
        "  --duration-hours <number>      Run duration limit in hours; <= 0 means unbounded"
            + " (default: 1)",
        "  --traces <number>              Total traces to generate; 0 means unbounded (default: 0)",
        "  --max-events <number>          Maximum events per trace (default: 20000)",
        "  --max-message-bytes <number>   Maximum single message bytes (default: 16384)",
        "  --exception-rate <number>      Probability a trace ends with an exception record"
            + " (default: 0.3)",
        "  --event-delay-millis <n>       Maximum random pause between events in milliseconds"
            + " (default: 4); 0 means full speed",
        "  --connect-timeout-seconds <n>  Authentication wait budget; fail fast instead of hanging"
            + " forever on a wrong host/port, bad credentials, or a server that is not up yet"
            + " (default: 30)",
        "  --output <path>                Reference output file (JSONL)"
            + " (default: ./dlog-resilience-reference.jsonl)",
        "  --seed <number>                Random seed for reproducible runs (default: random)",
        "",
        "Parameters for verify:",
        "  --url <value>                  DLog Web UI base URL (default: http://localhost:8080)",
        "  --user <name>                  Web UI user for authentication (default: admin)",
        "  --password <value>             Web UI password for authentication (default: pwd1)",
        "  --input <path>                 Reference input file (JSONL)"
            + " (default: ./dlog-resilience-reference.jsonl)",
        "  --threads <number>             Parallel trace fetch workers (default: 4)",
        "  --connect-timeout-seconds <n>  HTTP connect timeout; fail fast when the Web UI is not"
            + " reachable (default: 30)",
        "",
        "Parameters for throughput (all generate parameters except --event-delay-millis are"
            + " accepted):",
        "  --max-events <number>          Maximum events per trace (default: 200)",
        "  --start-rate-eps <number>      Initial shared event production rate in events per second"
            + " (default: 1000)",
        "  --min-rate-eps <number>        Lower bound for the auto-tuned rate (default: 50)",
        "  --adjust-interval-seconds <n>  How often the governor samples counters and adjusts the"
            + " rate (default: 2)",
        "",
        "  --help                         Show this help");
  }

  public String getHost() {
    return host;
  }

  public void setHost(String host) {
    this.host = host;
  }

  public int getPort() {
    return port;
  }

  public void setPort(int port) {
    this.port = port;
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

  public int getThreads() {
    return threads;
  }

  public void setThreads(int threads) {
    this.threads = threads;
  }

  public double getDurationHours() {
    return durationHours;
  }

  public void setDurationHours(double durationHours) {
    this.durationHours = durationHours;
  }

  public int getTraces() {
    return traces;
  }

  public void setTraces(int traces) {
    this.traces = traces;
  }

  public int getMaxEvents() {
    return maxEvents;
  }

  public void setMaxEvents(int maxEvents) {
    this.maxEvents = maxEvents;
  }

  public int getMaxMessageBytes() {
    return maxMessageBytes;
  }

  public void setMaxMessageBytes(int maxMessageBytes) {
    this.maxMessageBytes = maxMessageBytes;
  }

  public double getExceptionRate() {
    return exceptionRate;
  }

  public void setExceptionRate(double exceptionRate) {
    this.exceptionRate = exceptionRate;
  }

  public int getEventDelayMillis() {
    return eventDelayMillis;
  }

  public void setEventDelayMillis(int eventDelayMillis) {
    this.eventDelayMillis = eventDelayMillis;
  }

  public int getConnectTimeoutSeconds() {
    return connectTimeoutSeconds;
  }

  public void setConnectTimeoutSeconds(int connectTimeoutSeconds) {
    this.connectTimeoutSeconds = connectTimeoutSeconds;
  }

  public String getOutput() {
    return output;
  }

  public void setOutput(String output) {
    this.output = output;
  }

  public boolean isSeedExplicit() {
    return seedExplicit;
  }
}
