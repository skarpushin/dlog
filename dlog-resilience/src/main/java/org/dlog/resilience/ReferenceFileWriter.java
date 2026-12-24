package org.dlog.resilience;

import com.google.gson.Gson;
import java.io.Closeable;
import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * Writes the JSONL reference file for a generation run.
 *
 * <p>The file contains one JSON object per line: a {@code run} header, one {@code trace} record per
 * fully generated trace, and a final {@code summary} record. Together the records are an inventory
 * of exactly what the tool sent to slf4j; the verification mode later checks that all of it reached
 * the server. Records are written incrementally and flushed after each line, so a run that is
 * interrupted still leaves valid reference data for the traces that did complete. All methods are
 * synchronized because worker threads share one writer.
 */
public class ReferenceFileWriter implements Closeable {
  private final Gson gson = new Gson();
  private final String path;
  private final PrintWriter writer;

  public ReferenceFileWriter(String path) throws IOException {
    this.path = path;
    Path outputPath = Paths.get(path);
    Path parent = outputPath.toAbsolutePath().getParent();
    if (parent != null) {
      Files.createDirectories(parent);
    }
    writer = new PrintWriter(Files.newBufferedWriter(outputPath, StandardCharsets.UTF_8));
  }

  /** Writes the run header, which must be the first record written. */
  public synchronized void writeRunHeader(ReferenceRunHeaderDto header) throws IOException {
    writeLine(gson.toJson(header));
  }

  /** Writes reference metrics of one fully generated trace. */
  public synchronized void writeTrace(TraceReferenceDto reference) throws IOException {
    writeLine(gson.toJson(reference));
  }

  /** Writes the final run summary, which must be the last record written. */
  public synchronized void writeSummary(ReferenceRunSummaryDto summary) throws IOException {
    writeLine(gson.toJson(summary));
  }

  private void writeLine(String json) throws IOException {
    writer.println(json);
    writer.flush();
    if (writer.checkError()) {
      throw new IOException("Failed writing to reference file: " + path);
    }
  }

  @Override
  public synchronized void close() throws IOException {
    writer.flush();
    writer.close();
    if (writer.checkError()) {
      throw new IOException("Failed closing reference file: " + path);
    }
  }
}
