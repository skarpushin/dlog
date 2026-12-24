package org.dlog.client.code.api;

import org.dlog.client.code.dto.DLogInputParameters;

/**
 * Defines the service-boundary adapter that reads DLog identifiers from an incoming request and
 * writes them into the outgoing response headers.
 *
 * <p>A microservice that handles REST API HTTP calls uses this adapter in its outermost servlet
 * filter to read DLog information from the request and to populate the response headers with DLog
 * identifiers, which makes troubleshooting easier for support staff.
 */
public interface DLogBoundaryParametersAdapter<TRequest, TResponse> {

  DLogInputParameters tryRead(TRequest source);

  void set(TResponse response, LogSpan logSpan);
}
