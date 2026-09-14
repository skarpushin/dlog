package org.dlog.webapp.db.dao;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;

/**
 * Utility class for creating comma-separated list of fields from POJO-styled Row classes with
 * prefix and aliases. This allows for more concise SQL queries when selecting fields from multiple
 * tables.
 */
public class ColumnNamesLister {

  /**
   * @return A comma-separated list of fields with aliases
   */
  public static String fieldsList(Class<?> rowClass, String tableAlias, String columnPrefix) {
    List<String> fields = new ArrayList<>();

    // Process fields from the class itself
    enlistFields(rowClass, tableAlias, columnPrefix, fields);

    // Process fields from parent classes (except Object class)
    Class<?> superClass = rowClass.getSuperclass();
    while (superClass != null && !superClass.equals(Object.class)) {
      enlistFields(superClass, tableAlias, columnPrefix, fields);
      superClass = superClass.getSuperclass();
    }

    return String.join(", ", fields);
  }

  private static void enlistFields(
      Class<?> clazz, String tableAlias, String columnPrefix, List<String> fields) {
    for (Field field : clazz.getDeclaredFields()) {
      String fieldName = field.getName();
      // Convert camelCase to snake_case for database column names
      String columnName = camelToSnakeCase(fieldName);
      fields.add(tableAlias + "." + columnName + " AS " + columnPrefix + columnName);
    }
  }

  /**
   * Converts a camelCase string to snake_case. For example, "helloWorld" becomes "hello_world".
   *
   * @param camelCase The camelCase string
   * @return The snake_case string
   */
  private static String camelToSnakeCase(String camelCase) {
    return camelCase.replaceAll("([a-z])([A-Z])", "$1_$2").toLowerCase();
  }
}
