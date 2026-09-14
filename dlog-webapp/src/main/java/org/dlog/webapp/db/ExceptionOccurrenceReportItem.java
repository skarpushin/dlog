package org.dlog.webapp.db;

import java.util.HashSet;
import java.util.Set;
import org.dlog.webapp.db.rows.ExceptionHashRow;

public class ExceptionOccurrenceReportItem {
  private ExceptionHashRow row;
  private long count;
  private Set<String> affectedUsers = new HashSet<>();
  private Set<String> affectedServices = new HashSet<>();

  public Set<String> getAffectedServices() {
    return affectedServices;
  }

  public void setAffectedServices(Set<String> affectedServices) {
    this.affectedServices = affectedServices;
  }

  public Set<String> getAffectedUsers() {
    return affectedUsers;
  }

  public void setAffectedUsers(Set<String> affectedUsers) {
    this.affectedUsers = affectedUsers;
  }

  public long getCount() {
    return count;
  }

  public void setCount(long count) {
    this.count = count;
  }

  public ExceptionHashRow getRow() {
    return row;
  }

  public void setRow(ExceptionHashRow row) {
    this.row = row;
  }
}
