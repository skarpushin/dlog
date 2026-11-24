package org.dlog.resilience;

import java.util.Arrays;

/**
 * Command-line entry point of the resilience tool.
 *
 * <p>Supported modes:
 *
 * <ul>
 *   <li>{@code generate} (default) - generates random traces and submits them to a DLog server
 *       through the real end-to-end logging pipeline (slf4j &rarr; log4j2 &rarr; DLogAppender
 *       &rarr; Netty sender), writing reference data that describes exactly what was sent to slf4j.
 *   <li>{@code verify} - compares the reference file against what DLog returns, proving that
 *       everything sent to slf4j reached the server; not implemented yet.
 * </ul>
 *
 * <p>Exit codes: 0 - success, 1 - run failure (could not authenticate within the startup budget,
 * reference-file I/O, generation errors), 2 - usage error or unsupported mode. The run never fails
 * because of discarded events or undelivered writes: the generator sends data and records reference
 * data without validating the client-server communication.
 */
public class DLogResilienceTool {

  public static void main(String[] args) {
    for (String arg : args) {
      if ("--help".equals(arg) || "-h".equals(arg)) {
        System.out.println(GeneratorConfig.usage());
        return;
      }
    }

    String mode = "generate";
    String[] remainingArgs = args;
    if (args.length > 0 && !args[0].startsWith("--")) {
      mode = args[0];
      remainingArgs = Arrays.copyOfRange(args, 1, args.length);
    }

    switch (mode) {
      case "generate":
        System.exit(runGenerate(remainingArgs));
        return;
      case "verify":
        System.err.println("Mode 'verify' is not implemented yet.");
        System.exit(2);
        return;
      default:
        System.err.println("Unknown mode: " + mode);
        System.err.println();
        System.err.println(GeneratorConfig.usage());
        System.exit(2);
    }
  }

  private static int runGenerate(String[] args) {
    GeneratorConfig config;
    try {
      config = GeneratorConfig.parse(args);
      config.validate();
    } catch (IllegalArgumentException e) {
      System.err.println("Invalid arguments: " + e.getMessage());
      System.err.println();
      System.err.println(GeneratorConfig.usage());
      return 2;
    }
    return new GenerationRunner(config).run();
  }
}
