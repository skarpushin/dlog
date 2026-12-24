package org.dlog.client.appender.api;

/** Exposes the name, version, and node details of the running microservice. */
public interface MicroserviceExecutionInfo {
  String getServiceName();

  String getServiceVersion();

  /** Returns the IP address of the node on which the service runs. */
  String getNodeIp();

  /** Returns the name of the node on which the service runs. */
  String getNodeName();
}
