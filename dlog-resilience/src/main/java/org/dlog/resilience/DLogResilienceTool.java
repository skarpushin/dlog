package org.dlog.resilience;

import java.util.Arrays;

/**
 * Runs the resilience tool from the command line.
 *
 * <p>The tool supports the following modes.
 *
 * <ul>
 *   <li>In the {@code generate} mode (default), the tool generates random traces and submits them
 *       to a DLog server through the real end-to-end logging pipeline (slf4j &rarr; log4j2 &rarr;
 *       DLogAppender &rarr; Netty sender), writing reference data that describes exactly what was
 *       sent to slf4j.
 *   <li>In the {@code verify} mode, the tool reads the reference file written by {@code generate},
 *       logs into the DLog Web UI, fetches every referenced trace through its JSON API, recomputes
 *       the reference metrics from the returned messages and compares them with the reference data,
 *       proving that everything sent to slf4j reached the server.
 *   <li>In the {@code throughput} mode, the tool runs a paced variant of {@code generate} that
 *       continuously adapts its event production rate to measure the maximum end-to-end throughput
 *       the pipeline absorbs without discarding events.
 * </ul>
 *
 * <p>The tool exits with code 0 on success, 1 on run failure and 2 on a usage error or an
 * unsupported mode. For {@code generate}, failure means authentication that did not succeed within
 * the startup budget, reference-file I/O, or generation errors. For {@code verify}, failure means
 * missing traces, traces with mismatched event counts, messages lengths or messages hashes, fetch
 * errors, or problems reading the reference file / logging in to the Web UI.
 */
public class DLogResilienceTool {

  /** Mode the tool runs in. The argument value is how the mode is named on the command line. */
  public enum Mode {
    GENERATE("generate"),
    VERIFY("verify"),
    THROUGHPUT("throughput");

    private final String argumentValue;

    Mode(String argumentValue) {
      this.argumentValue = argumentValue;
    }

    /**
     * @return the mode named that way on the command line, or {@code null} when there is none
     */
    public static Mode fromArgumentValue(String argumentValue) {
      for (Mode mode : values()) {
        if (mode.argumentValue.equals(argumentValue)) {
          return mode;
        }
      }
      return null;
    }
  }

  public static void main(String[] args) {
    for (String arg : args) {
      if ("--help".equals(arg) || "-h".equals(arg)) {
        System.out.println(GeneratorConfig.usage());
        return;
      }
    }

    Mode mode = Mode.GENERATE;
    String[] remainingArgs = args;
    if (args.length > 0 && !args[0].startsWith("--")) {
      mode = Mode.fromArgumentValue(args[0]);
      if (mode == null) {
        System.err.println("Unknown mode: " + args[0]);
        System.err.println();
        System.err.println(GeneratorConfig.usage());
        System.exit(2);
      }
      remainingArgs = Arrays.copyOfRange(args, 1, args.length);
    }

    switch (mode) {
      case GENERATE:
        System.exit(runGenerate(remainingArgs));
        return;
      case VERIFY:
        System.exit(runVerify(remainingArgs));
        return;
      case THROUGHPUT:
        System.exit(runThroughput(remainingArgs));
        return;
      default:
        throw new IllegalStateException("Unexpected mode: " + mode);
    }
  }

  private static int runGenerate(String[] args) {
    GeneratorConfig config;
    try {
      config = GeneratorConfig.parse(args);
      config.validate();
    } catch (IllegalArgumentException e) {
      ErrorReports.print("Invalid arguments", e);
      System.err.println();
      System.err.println(GeneratorConfig.usage());
      return 2;
    }
    return new GenerationRunner(config).run();
  }

  private static int runThroughput(String[] args) {
    ThroughputConfig config;
    try {
      config = ThroughputConfig.parse(args);
      config.validate();
    } catch (IllegalArgumentException e) {
      ErrorReports.print("Invalid arguments", e);
      System.err.println();
      System.err.println(GeneratorConfig.usage());
      return 2;
    }
    return new ThroughputRunner(config).run();
  }

  private static int runVerify(String[] args) {
    VerifyConfig config;
    try {
      config = VerifyConfig.parse(args);
      config.validate();
    } catch (IllegalArgumentException e) {
      ErrorReports.print("Invalid arguments", e);
      System.err.println();
      System.err.println(GeneratorConfig.usage());
      return 2;
    }
    VerifyResult result = new VerifyRunner(config, new DLogWebUiClient(config)).run();
    return result.isSuccess() ? 0 : 1;
  }
}
