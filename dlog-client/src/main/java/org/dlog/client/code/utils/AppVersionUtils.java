package org.dlog.client.code.utils;

public class AppVersionUtils {
  public static String getImplementationTitle(Class<?> fromClass) {
    try {
      return fromClass.getPackage().getImplementationTitle();
    } catch (Exception var6) {
      return "dev";
    }
  }

  public static String getImplementationVersion(Class<?> fromClass) {
    try {
      return fromClass.getPackage().getImplementationVersion();
    } catch (Exception var6) {
      return "dev";
    }
  }
}
