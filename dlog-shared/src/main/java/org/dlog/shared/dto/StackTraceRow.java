package org.dlog.shared.dto;

import java.io.Serializable;

public class StackTraceRow implements Serializable {
  private String className;
  private String methodName;
  private String fileName;
  private int lineNumber;

  private String moduleName;
  private String moduleVersion;

  @Override
  public String toString() {
    StringBuilder ret = new StringBuilder();
    toString(ret);
    return ret.toString();
  }

  public void toString(StringBuilder appendTo) {
    appendTo.append(className).append(".").append(methodName);

    if (lineNumber == -2) {
      appendTo.append("(Native method)");
    } else if (fileName == null) {
      appendTo.append("(Unknown source)");
    } else {
      appendTo.append("(").append(fileName);
      if (lineNumber != 0) {
        appendTo.append(":").append(lineNumber);
      }
      appendTo.append(")");
    }
  }

  public String getClassName() {
    return className;
  }

  public void setClassName(String className) {
    this.className = className;
  }

  public String getFileName() {
    return fileName;
  }

  public void setFileName(String fileName) {
    this.fileName = fileName;
  }

  public String getModuleName() {
    return moduleName;
  }

  public void setModuleName(String moduleName) {
    this.moduleName = moduleName;
  }

  public String getMethodName() {
    return methodName;
  }

  public void setMethodName(String methodName) {
    this.methodName = methodName;
  }

  public int getLineNumber() {
    return lineNumber;
  }

  public void setLineNumber(int lineNumber) {
    this.lineNumber = lineNumber;
  }

  public String getModuleVersion() {
    return moduleVersion;
  }

  public void setModuleVersion(String moduleVersion) {
    this.moduleVersion = moduleVersion;
  }
}
