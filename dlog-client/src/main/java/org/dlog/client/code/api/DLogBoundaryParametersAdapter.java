package org.dlog.client.code.api;

import org.dlog.client.code.dto.DLogInputParameters;

/**
 * This interface is to be used in services boundary code. I.e. if we have microservice that handles
 * REST API HTTP calls, then such interface will be used in first-most servlet filter to obtain DLog
 * info from HTTP Request and populate HTTP Response headers with DLog IDs for making it easier for
 * support staff to troubleshoot issues if any.
 */
public interface DLogBoundaryParametersAdapter<TRequest, TResponse> {

  DLogInputParameters tryRead(TRequest source);

  void set(TResponse response, LogSpan logSpan);
}
