package org.dlog.webapp.logs_persister;

import java.time.LocalDate;
import java.util.Objects;

/**
 * Identifies one file shard of stored log lines: the UTC date of the directory which contains the
 * shard file and the index of the file inside that directory. Together they name the file, see
 * {@link LogLinesIoService}.
 */
public class FileShard {
  private LocalDate date;
  private int index;

  public LocalDate getDate() {
    return date;
  }

  public void setDate(LocalDate date) {
    this.date = date;
  }

  public int getIndex() {
    return index;
  }

  public void setIndex(int index) {
    this.index = index;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof FileShard otherFileShard)) {
      return false;
    }
    return index == otherFileShard.index && Objects.equals(date, otherFileShard.date);
  }

  @Override
  public int hashCode() {
    return Objects.hash(date, index);
  }

  @Override
  public String toString() {
    return date + "/" + index;
  }
}
