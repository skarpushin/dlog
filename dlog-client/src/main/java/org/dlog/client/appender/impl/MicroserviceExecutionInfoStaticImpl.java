package org.dlog.client.appender.impl;

import org.dlog.client.appender.api.MicroserviceExecutionInfo;

public class MicroserviceExecutionInfoStaticImpl implements MicroserviceExecutionInfo {
  private final String serviceName;
  private final String serviceVersion;
  private final String nodeIp;
  private final String nodeName;

  public MicroserviceExecutionInfoStaticImpl(
      String serviceName, String serviceVersion, String nodeIp, String nodeName) {
    this.serviceName = serviceName;
    this.serviceVersion = serviceVersion;
    this.nodeIp = nodeIp;
    this.nodeName = nodeName;
  }

  @Override
  public String getServiceName() {
    return serviceName;
  }

  @Override
  public String getServiceVersion() {
    return serviceVersion;
  }

  @Override
  public String getNodeIp() {
    return nodeIp;
  }

  @Override
  public String getNodeName() {
    return nodeName;
  }
}
