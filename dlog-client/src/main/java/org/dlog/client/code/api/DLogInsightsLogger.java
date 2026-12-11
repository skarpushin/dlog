package org.dlog.client.code.api;

public interface DLogInsightsLogger {

  void setAction(String action);

  void setUser(String user);

  void setIP(String ip);

  void setTenantId(String tenantId);
}
