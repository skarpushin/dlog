package org.dlog.client.code.api;

/**
 * This interface is supposed to be used in service boundary code. Similarly to {@link
 * DLogBoundaryParametersAdapter} impl of this interface supposed to be capable of extracting some
 * meaningful information regarding facade request. This information supposed to describe Action
 * that is being handled. This information then will be included in Log Events
 *
 * @param <T> type of request
 */
public interface DLogActionDiscover<T> {
  String discover(T source);
}
