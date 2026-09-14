package org.dlog.webapp.controllers;

import org.dlog.webapp.db.rows.SpanRow;

public class SpanDto {
  private String timestamp;
  private SpanRow row;

  public SpanRow getRow() {
    return row;
  }

  public void setRow(SpanRow row) {
    this.row = row;
  }

  public String getTimestamp() {
    return timestamp;
  }

  public void setTimestamp(String timestamp) {
    this.timestamp = timestamp;
  }
}
