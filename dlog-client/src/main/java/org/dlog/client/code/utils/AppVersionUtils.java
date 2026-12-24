package org.dlog.client.code.utils;

/** Reads the implementation title and version of the package a class was loaded from. */
public final class AppVersionUtils {
  private AppVersionUtils() {}

  /**
   * Returns the implementation title from the manifest of the archive the class was loaded from.
   *
   * @param fromClass the class whose archive is asked for its title
   * @return the implementation title, {@code "dev"} when the class was loaded without a package or
   *     the archive does not set it
   */
  public static String getImplementationTitle(Class<?> fromClass) {
    try {
      return fromClass.getPackage().getImplementationTitle();
    } catch (Exception ignored) {
      return "dev";
    }
  }

  /**
   * Returns the implementation version from the manifest of the archive the class was loaded from.
   *
   * @param fromClass the class whose archive is asked for its version
   * @return the implementation version, {@code "dev"} when the class was loaded without a package
   *     or the archive does not set it
   */
  public static String getImplementationVersion(Class<?> fromClass) {
    try {
      return fromClass.getPackage().getImplementationVersion();
    } catch (Exception ignored) {
      return "dev";
    }
  }
}
