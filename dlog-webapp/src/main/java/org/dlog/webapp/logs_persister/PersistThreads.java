package org.dlog.webapp.logs_persister;

/**
 * Names of the threads which persist log events. DLog does not send the log events of these threads
 * into itself, see {@link org.dlog.webapp.own_logs.NoPersistThreadFilter}, therefore the name of
 * each of them starts with {@link #NAME_PREFIX}.
 */
public final class PersistThreads {

  /** Prefix of the name of every thread which persists log events. */
  public static final String NAME_PREFIX = "dlog-persist-";

  private PersistThreads() {}
}
