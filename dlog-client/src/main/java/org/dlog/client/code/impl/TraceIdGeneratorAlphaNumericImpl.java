package org.dlog.client.code.impl;

import com.google.common.base.Preconditions;
import java.util.Random;
import org.dlog.client.code.api.TraceIdGenerator;

public class TraceIdGeneratorAlphaNumericImpl implements TraceIdGenerator {
  protected final int length;

  /** The characters O and l are absent so that generated identifiers remain human-readable. */
  protected String alphabet = "ABCDEFGHIJKLMNPQRSTUVWXYZ0123456789abcdefghijkmnopqrstuvwxyz_";

  protected static final Random random = new Random();

  public TraceIdGeneratorAlphaNumericImpl() {
    this(8);
  }

  public TraceIdGeneratorAlphaNumericImpl(int length) {
    super();
    Preconditions.checkArgument(length > 6, "length supposed to be larger than 6");
    this.length = length;
  }

  @Override
  public String generate() {
    StringBuilder ret = new StringBuilder();
    while (ret.length() < length) {
      int next = random.nextInt(alphabet.length());
      ret.append(alphabet.charAt(next));
    }
    return ret.toString();
  }

  public int getLength() {
    return length;
  }

  public String getAlphabet() {
    return alphabet;
  }

  public void setAlphabet(String alphabet) {
    this.alphabet = alphabet;
  }
}
