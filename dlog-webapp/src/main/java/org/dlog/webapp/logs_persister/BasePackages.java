package org.dlog.webapp.logs_persister;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Maps the base packages of the own code as the user enters them on the own-code-packages page into
 * the stored form, a package prefix terminated with a dot, e.g. {@code "com.example."}. It does not
 * judge the entries: {@link org.dlog.webapp.db.validation.OwnCodePackageRowValidation} does that
 * before a row is stored.
 */
public final class BasePackages {
  private BasePackages() {}

  /**
   * Parses base packages entered as free text, one per line; surrounding whitespace and empty lines
   * are ignored.
   *
   * @return distinct {@linkplain #normalize(String) normalized} base packages, in the order of
   *     entry; {@code null} text yields an empty list
   */
  public static List<String> parse(String text) {
    if (text == null) {
      return List.of();
    }
    Set<String> ret = new LinkedHashSet<>();
    for (String line : text.split("\\R")) {
      if (!line.trim().isEmpty()) {
        ret.add(normalize(line));
      }
    }
    return List.copyOf(ret);
  }

  /**
   * Maps the entered package into a package prefix terminated with a dot, whatever was entered.
   *
   * @param basePackage package as entered, with or without the terminating dot
   * @return the entry without surrounding whitespace, terminated with a single dot, e.g. {@code
   *     "com.example."}
   */
  public static String normalize(String basePackage) {
    String ret = basePackage.trim();
    return ret.endsWith(".") ? ret : ret + ".";
  }
}
