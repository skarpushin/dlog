package org.dlog.webapp;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collection;
import java.util.List;

/**
 * The paths of the pages of the WebUI, grouped by the role which opens them, and the assertions on
 * the menu of a rendered page: a page links only to the pages which the user may open.
 */
public final class MenuLinks {

  /** The pages which read the stored logs. {@code ROLE_DLOG_READ} opens them. */
  public static final List<String> READING_PAGES = List.of("/", "/exceptions", "/metrics");

  /** The pages which configure the WebUI. {@code ROLE_DLOG_CONFIGURE} opens them. */
  public static final List<String> CONFIGURATION_PAGES =
      List.of("/ingestion-credentials", "/own-code-packages");

  private MenuLinks() {}

  /**
   * Verifies that the page carries a link to each given path. A link to a path with query
   * parameters does not count.
   */
  public static void assertLinksTo(String page, Collection<String> paths) {
    for (String path : paths) {
      assertTrue(page.contains("href=\"" + path + "\""), "the page does not link to " + path);
    }
  }

  /** Verifies that the page carries no link to any of the given paths. */
  public static void assertLinksToNoneOf(String page, Collection<String> paths) {
    for (String path : paths) {
      assertFalse(page.contains("href=\"" + path + "\""), "the page links to " + path);
    }
  }

  /**
   * Verifies that the page offers a user who may only read every page which reads the stored logs
   * and no page which configures the WebUI.
   */
  public static void assertMenuOfReader(String page) {
    assertLinksTo(page, READING_PAGES);
    assertLinksToNoneOf(page, CONFIGURATION_PAGES);
  }
}
