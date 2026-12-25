package org.dlog.webapp.traces;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.PrintWriter;
import java.io.StringWriter;
import org.junit.jupiter.api.Test;

class PrintWriterWrapperTest {

  private final StringWriter target = new StringWriter();
  private final PrintWriterWrapper text = new PrintWriterWrapper(new PrintWriter(target));

  @Test
  void writesTextAndLineEnds() {
    text.print("first").println().println("second");

    assertEquals("first\nsecond\n", target.toString().replace("\r\n", "\n"));
  }

  @Test
  void leavesAMissingTextOutAndStillEndsItsLine() {
    text.print(null).print("span").println((String) null).println((String) null);

    assertEquals("span\n\n", target.toString().replace("\r\n", "\n"));
  }

  @Test
  void writesFormattedText() {
    text.printf("Trace ID: %s, took %d ms", "t1", 42);

    assertEquals("Trace ID: t1, took 42 ms", target.toString());
  }
}
