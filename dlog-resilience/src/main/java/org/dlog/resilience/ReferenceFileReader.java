package org.dlog.resilience;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonSyntaxException;
import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;

/**
 * Reads the JSONL reference file written by {@link ReferenceFileWriter}.
 *
 * <p>Routes every line by its {@code recordType} field: {@code run} (header), {@code trace} and
 * {@code summary}. Blank lines are skipped; lines that are not valid JSON or carry an unknown
 * record type are counted as malformed and otherwise ignored, so an interrupted run (missing header
 * or summary, trailing garbage from a torn write) still yields usable reference data.
 *
 * <p>The header and summary are optional ({@code null} when absent); the trace records are what the
 * verification run compares against the server.
 */
public class ReferenceFileReader {
  private final Gson gson = new Gson();
  private final List<TraceReference> traces = new ArrayList<>();
  private ReferenceRunHeader header;
  private ReferenceRunSummary summary;
  private long malformedLines;

  private ReferenceFileReader() {}

  /** Reads the whole file. */
  public static ReferenceFileReader read(String path) throws IOException {
    ReferenceFileReader reader = new ReferenceFileReader();
    try (BufferedReader in = Files.newBufferedReader(Paths.get(path), StandardCharsets.UTF_8)) {
      String line;
      while ((line = in.readLine()) != null) {
        reader.readLine(line);
      }
    }
    return reader;
  }

  private void readLine(String line) {
    if (line.isBlank()) {
      return;
    }
    try {
      JsonObject obj = JsonParser.parseString(line).getAsJsonObject();
      String recordType =
          obj.has("recordType") && obj.get("recordType").isJsonPrimitive()
              ? obj.get("recordType").getAsString()
              : null;
      switch (recordType == null ? "" : recordType) {
        case "run":
          header = gson.fromJson(line, ReferenceRunHeader.class);
          break;
        case "trace":
          TraceReference trace = gson.fromJson(line, TraceReference.class);
          if (trace.getTraceId() == null || trace.getTraceId().isBlank()) {
            malformedLines++;
          } else {
            traces.add(trace);
          }
          break;
        case "summary":
          summary = gson.fromJson(line, ReferenceRunSummary.class);
          break;
        default:
          malformedLines++;
      }
    } catch (JsonSyntaxException | IllegalStateException e) {
      // IllegalStateException: valid JSON that is not an object at all
      malformedLines++;
    }
  }

  /** Trace records to verify, in file order. */
  public List<TraceReference> getTraces() {
    return traces;
  }

  /** Run header record, or {@code null} when the file has none (interrupted run). */
  public ReferenceRunHeader getHeader() {
    return header;
  }

  /** Summary record, or {@code null} when the file has none (interrupted run). */
  public ReferenceRunSummary getSummary() {
    return summary;
  }

  /** Number of skipped lines: blank-line-free garbage, unknown record types, traceless traces. */
  public long getMalformedLines() {
    return malformedLines;
  }
}
