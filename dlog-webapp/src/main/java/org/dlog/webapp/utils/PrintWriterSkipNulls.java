package org.dlog.webapp.utils;

import java.io.PrintWriter;
import java.util.Locale;

/**
 * A PrintWriter wrapper that skips null arguments in print and println methods. All other methods
 * are delegated to the wrapped PrintWriter instance.
 */
public class PrintWriterSkipNulls extends PrintWriter {
  private final PrintWriter delegate;

  /**
   * Creates a new PrintWriterSkipNulls that wraps the specified PrintWriter.
   *
   * @param delegate the PrintWriter to delegate to
   */
  public PrintWriterSkipNulls(PrintWriter delegate) {
    super(delegate);
    this.delegate = delegate;
  }

  // Override print methods to skip null arguments

  @Override
  public void print(String s) {
    if (s != null) {
      delegate.print(s);
    }
  }

  @Override
  public void println(String s) {
    if (s != null) {
      delegate.println(s);
    } else {
      delegate.println("");
    }
  }

  @Override
  public void print(Object obj) {
    if (obj != null) {
      delegate.print(obj);
    }
  }

  @Override
  public void println(Object obj) {
    if (obj != null) {
      delegate.println(obj);
    } else {
      delegate.println("");
    }
  }

  @Override
  public void print(char[] s) {
    if (s != null) {
      delegate.print(s);
    }
  }

  @Override
  public void println(char[] s) {
    if (s != null) {
      delegate.println(s);
    } else {
      delegate.println("");
    }
  }

  // The following methods don't need null checks as they handle primitive types

  @Override
  public void print(boolean b) {
    delegate.print(b);
  }

  @Override
  public void println(boolean b) {
    delegate.println(b);
  }

  @Override
  public void print(char c) {
    delegate.print(c);
  }

  @Override
  public void println(char c) {
    delegate.println(c);
  }

  @Override
  public void print(int i) {
    delegate.print(i);
  }

  @Override
  public void println(int i) {
    delegate.println(i);
  }

  @Override
  public void print(long l) {
    delegate.print(l);
  }

  @Override
  public void println(long l) {
    delegate.println(l);
  }

  @Override
  public void print(float f) {
    delegate.print(f);
  }

  @Override
  public void println(float f) {
    delegate.println(f);
  }

  @Override
  public void print(double d) {
    delegate.print(d);
  }

  @Override
  public void println(double d) {
    delegate.println(d);
  }

  @Override
  public void println() {
    delegate.println();
  }

  // Override other methods to delegate to the wrapped PrintWriter

  @Override
  public PrintWriter printf(String format, Object... args) {
    delegate.printf(format, args);
    return this;
  }

  @Override
  public PrintWriter printf(Locale l, String format, Object... args) {
    delegate.printf(l, format, args);
    return this;
  }

  @Override
  public PrintWriter format(String format, Object... args) {
    delegate.format(format, args);
    return this;
  }

  @Override
  public PrintWriter format(Locale l, String format, Object... args) {
    delegate.format(l, format, args);
    return this;
  }

  @Override
  public PrintWriter append(CharSequence csq) {
    delegate.append(csq);
    return this;
  }

  @Override
  public PrintWriter append(CharSequence csq, int start, int end) {
    delegate.append(csq, start, end);
    return this;
  }

  @Override
  public PrintWriter append(char c) {
    delegate.append(c);
    return this;
  }

  @Override
  public void write(int c) {
    delegate.write(c);
  }

  @Override
  public void write(char[] buf, int off, int len) {
    delegate.write(buf, off, len);
  }

  @Override
  public void write(char[] buf) {
    if (buf != null) {
      delegate.write(buf);
    }
  }

  @Override
  public void write(String s, int off, int len) {
    if (s != null) {
      delegate.write(s, off, len);
    }
  }

  @Override
  public void write(String s) {
    if (s != null) {
      delegate.write(s);
    }
  }

  @Override
  public boolean checkError() {
    return delegate.checkError();
  }

  @Override
  public void flush() {
    delegate.flush();
  }

  @Override
  public void close() {
    delegate.close();
  }
}
