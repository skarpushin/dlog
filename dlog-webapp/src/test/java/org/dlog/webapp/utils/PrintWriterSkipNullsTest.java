package org.dlog.webapp.utils;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.PrintWriter;
import java.io.StringWriter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

public class PrintWriterSkipNullsTest {

  private StringWriter stringWriter;
  private PrintWriterSkipNulls printWriterSkipNulls;

  @BeforeEach
  public void setUp() {
    stringWriter = new StringWriter();
    PrintWriter printWriter = new PrintWriter(stringWriter);
    printWriterSkipNulls = new PrintWriterSkipNulls(printWriter);
  }

  @Test
  public void testPrintString_WithNonNullValue() {
    // When
    printWriterSkipNulls.print("test");
    printWriterSkipNulls.flush();

    // Then
    assertEquals("test", stringWriter.toString());
  }

  @Test
  public void testPrintString_WithNullValue() {
    // When
    printWriterSkipNulls.print((String) null);
    printWriterSkipNulls.flush();

    // Then
    assertEquals("", stringWriter.toString());
  }

  @Test
  public void testPrintlnString_WithNonNullValue() {
    // When
    printWriterSkipNulls.println("test");
    printWriterSkipNulls.flush();

    // Then
    assertEquals("test" + System.lineSeparator(), stringWriter.toString());
  }

  @Test
  public void testPrintlnString_WithNullValue() {
    // When
    printWriterSkipNulls.println((String) null);
    printWriterSkipNulls.flush();

    // Then
    assertEquals(System.lineSeparator(), stringWriter.toString());
  }

  @Test
  public void testPrintObject_WithNonNullValue() {
    // When
    Object obj =
        new Object() {
          @Override
          public String toString() {
            return "testObject";
          }
        };
    printWriterSkipNulls.print(obj);
    printWriterSkipNulls.flush();

    // Then
    assertEquals("testObject", stringWriter.toString());
  }

  @Test
  public void testPrintObject_WithNullValue() {
    // When
    printWriterSkipNulls.print((Object) null);
    printWriterSkipNulls.flush();

    // Then
    assertEquals("", stringWriter.toString());
  }

  @Test
  public void testPrintlnObject_WithNonNullValue() {
    // When
    Object obj =
        new Object() {
          @Override
          public String toString() {
            return "testObject";
          }
        };
    printWriterSkipNulls.println(obj);
    printWriterSkipNulls.flush();

    // Then
    assertEquals("testObject" + System.lineSeparator(), stringWriter.toString());
  }

  @Test
  public void testPrintlnObject_WithNullValue() {
    // When
    printWriterSkipNulls.println((Object) null);
    printWriterSkipNulls.flush();

    // Then
    assertEquals(System.lineSeparator(), stringWriter.toString());
  }

  @Test
  public void testPrintCharArray_WithNonNullValue() {
    // When
    char[] chars = {'t', 'e', 's', 't'};
    printWriterSkipNulls.print(chars);
    printWriterSkipNulls.flush();

    // Then
    assertEquals("test", stringWriter.toString());
  }

  @Test
  public void testPrintCharArray_WithNullValue() {
    // When
    printWriterSkipNulls.print((char[]) null);
    printWriterSkipNulls.flush();

    // Then
    assertEquals("", stringWriter.toString());
  }

  @Test
  public void testPrintlnCharArray_WithNonNullValue() {
    // When
    char[] chars = {'t', 'e', 's', 't'};
    printWriterSkipNulls.println(chars);
    printWriterSkipNulls.flush();

    // Then
    assertEquals("test" + System.lineSeparator(), stringWriter.toString());
  }

  @Test
  public void testPrintlnCharArray_WithNullValue() {
    // When
    printWriterSkipNulls.println((char[]) null);
    printWriterSkipNulls.flush();

    // Then
    assertEquals(System.lineSeparator(), stringWriter.toString());
  }

  @Test
  public void testWriteString_WithNonNullValue() {
    // When
    printWriterSkipNulls.write("test");
    printWriterSkipNulls.flush();

    // Then
    assertEquals("test", stringWriter.toString());
  }

  @Test
  public void testWriteString_WithNullValue() {
    // When
    printWriterSkipNulls.write((String) null);
    printWriterSkipNulls.flush();

    // Then
    assertEquals("", stringWriter.toString());
  }

  @Test
  public void testWriteCharArray_WithNonNullValue() {
    // When
    char[] chars = {'t', 'e', 's', 't'};
    printWriterSkipNulls.write(chars);
    printWriterSkipNulls.flush();

    // Then
    assertEquals("test", stringWriter.toString());
  }

  @Test
  public void testWriteCharArray_WithNullValue() {
    // When
    printWriterSkipNulls.write((char[]) null);
    printWriterSkipNulls.flush();

    // Then
    assertEquals("", stringWriter.toString());
  }

  @Test
  public void testMixedOperations() {
    // When
    printWriterSkipNulls.print("Hello");
    printWriterSkipNulls.print((String) null);
    printWriterSkipNulls.print(" ");
    printWriterSkipNulls.println("World");
    printWriterSkipNulls.println((String) null);
    printWriterSkipNulls.flush();

    // Then
    assertEquals(
        "Hello World" + System.lineSeparator() + System.lineSeparator(), stringWriter.toString());
  }
}
