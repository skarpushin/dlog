package org.dlog.webapp.controllers;

import java.util.Comparator;
import org.dlog.webapp.db.ExceptionOccurrenceDto;

/**
 * Order the exceptions page lists its exceptions in. The request value is how the {@code sort}
 * parameter of the page names the order.
 */
enum ExceptionSort {
  COUNT_ASC("count_asc"),
  COUNT_DESC("count_desc");

  private final String requestValue;

  ExceptionSort(String requestValue) {
    this.requestValue = requestValue;
  }

  /**
   * Finds the order which the request parameter names.
   *
   * @return the order named that way, or {@code null} when the parameter names none
   */
  static ExceptionSort fromRequestValue(String requestValue) {
    for (ExceptionSort sort : values()) {
      if (sort.requestValue.equals(requestValue)) {
        return sort;
      }
    }
    return null;
  }

  /** Returns how the {@code sort} parameter of the page names this order. */
  String getRequestValue() {
    return requestValue;
  }

  /**
   * Orders the occurrences of the exceptions page. By default they come as they were last seen, the
   * newest first; a given order sorts them by the number of occurrences instead.
   *
   * @param sort order the page asks for, or {@code null} for the default one
   */
  static Comparator<ExceptionOccurrenceDto> order(ExceptionSort sort) {
    if (sort == COUNT_ASC) {
      return Comparator.comparingLong(ExceptionOccurrenceDto::getCount);
    }
    if (sort == COUNT_DESC) {
      return Comparator.comparingLong(ExceptionOccurrenceDto::getCount).reversed();
    }
    return Comparator.comparingLong(occurrence -> occurrence.getRow().getLastSeenAt());
  }
}
