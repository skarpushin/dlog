package org.dlog.webapp.db.rows;

import org.summerb.easycrud.row.HasAutoincrementId;

/**
 * Represents a base package of the services' own code, e.g. {@code com.example.}. The frames of an
 * exception stack trace which belong to one of the configured packages are stored as the filtered
 * stack trace example of the exception.
 */
public class OwnCodePackageRow implements HasAutoincrementId {
  private Long id;

  /** Holds the package prefix terminated with a dot, e.g. {@code "com.example."}. */
  private String basePackage;

  @Override
  public Long getId() {
    return id;
  }

  @Override
  public void setId(Long id) {
    this.id = id;
  }

  public String getBasePackage() {
    return basePackage;
  }

  public void setBasePackage(String basePackage) {
    this.basePackage = basePackage;
  }
}
