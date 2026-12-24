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
 * <p>Routes every line by its {@code recordType} field, which is one of {@code run} (the header),
 * {@code trace} and {@code summary}. Blank lines are skipped; lines that are not valid JSON or
 * carry an unknown record type are counted as malformed and otherwise ignored, so an interrupted
 * run (missing header or summary, trailing garbage from a torn write) still yields usable reference
 * data.
 *
 * <p>The header and summary are optional ({@code null} when absent); the trace records are what the
 * verification run compares against the server.
 */
public class ReferenceFileReader {

  /** Type of a line of the reference file, named by the {@code recordType} field of the line. */
  private enum RecordType {
    RUN("run"),
    TRACE("trace"),
    SUMMARY("summary");

    private final String fieldValue;

    RecordType(String fieldValue) {
      this.fieldValue = fieldValue;
    }

    /**
     * @return the record type named that way in a line, or {@code null} when there is none
     */
    static RecordType fromFieldValue(String fieldValue) {
      for (RecordType recordType : values()) {
        if (recordType.fieldValue.equals(fieldValue)) {
          return recordType;
        }
      }
      return null;
    }
  }

  private final Gson gson = new Gson();
  private final List<TraceReferenceDto> traces = new ArrayList<>();
  private ReferenceRunHeaderDto header;
  private ReferenceRunSummaryDto summary;
  private long malformedLines;

  private ReferenceFileReader() {}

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
      String recordTypeField =
          obj.has("recordType") && obj.get("recordType").isJsonPrimitive()
              ? obj.get("recordType").getAsString()
              : null;
      RecordType recordType = RecordType.fromFieldValue(recordTypeField);
      if (recordType == null) {
        malformedLines++;
        return;
      }
      switch (recordType) {
        case RUN:
          header = gson.fromJson(line, ReferenceRunHeaderDto.class);
          break;
        case TRACE:
          TraceReferenceDto trace = gson.fromJson(line, TraceReferenceDto.class);
          if (trace.getTraceId() == null || trace.getTraceId().isBlank()) {
            malformedLines++;
          } else {
            traces.add(trace);
          }
          break;
        case SUMMARY:
          summary = gson.fromJson(line, ReferenceRunSummaryDto.class);
          break;
        default:
          throw new IllegalStateException("Unexpected record type: " + recordType);
      }
    } catch (JsonSyntaxException | IllegalStateException e) {
      // IllegalStateException: valid JSON that is not an object at all. The line is counted and
      // the count is reported in the summary of the verify run
      malformedLines++;
    }
  }

  /**
   * Returns the trace records to verify, in file order; the list is empty when the file contains
   * none.
   */
  public List<TraceReferenceDto> getTraces() {
    return traces;
  }

  /**
   * Returns the run header record, or {@code null} when the file has none because the run was
   * interrupted.
   */
  public ReferenceRunHeaderDto getHeader() {
    return header;
  }

  /**
   * Returns the summary record, or {@code null} when the file has none because the run was
   * interrupted.
   */
  public ReferenceRunSummaryDto getSummary() {
    return summary;
  }

  /**
   * Returns the number of skipped lines, which are garbage lines, lines with an unknown record type
   * and trace records without a trace id.
   */
  public long getMalformedLines() {
    return malformedLines;
  }
}
