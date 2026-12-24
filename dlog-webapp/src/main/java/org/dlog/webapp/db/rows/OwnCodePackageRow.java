package org.dlog.webapp.db.rows;

import org.summerb.easycrud.row.HasAutoincrementId;

/**
 * Represents a base package of the services' own code, e.g. {@code com.example.}. When an exception
 * stack trace contains frames from one of the configured packages, only those frames are used to
 * calculate the exception hash and they are stored as the filtered stack trace example.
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
