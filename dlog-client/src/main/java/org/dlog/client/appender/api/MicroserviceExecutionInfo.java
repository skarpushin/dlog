package org.dlog.client.appender.api;

/** Gives general information about the microservice that is running */
public interface MicroserviceExecutionInfo {
  String getServiceName();

  String getServiceVersion();

  /**
   * @return node ip on which service is running
   */
  String getNodeIp();

  /**
   * @return node name on which service is running
   */
  String getNodeName();
}
