package org.dlog.webapp.live_updates.impl;

/**
 * Keeps the page watches of the WebUI, see {@link LiveUpdatesRegistryImpl}. A watch tells it when
 * its stream ended.
 */
interface WatchRegistry {

  /** Forgets the watch of a page whose stream ended. */
  void forget(PageWatch watch);
}
