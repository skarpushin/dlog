package org.dlog.webapp.traces_index;

/**
 * Carries the progress of one log-contents search to the page which watches it. The message is
 * ready to be shown as it is; the counts let the page draw the progress bar of the search.
 */
public class LogSearchProgressDto {

  /** Holds the description of the progress of the search, ready to be shown to the user. */
  private String message;

  /** Holds how many traces the search analyzed so far. */
  private int scannedCount;

  /** Holds the largest number of traces the search analyzes. */
  private int scanLimit;

  public String getMessage() {
    return message;
  }

  public void setMessage(String message) {
    this.message = message;
  }

  public int getScannedCount() {
    return scannedCount;
  }

  public void setScannedCount(int scannedCount) {
    this.scannedCount = scannedCount;
  }

  public int getScanLimit() {
    return scanLimit;
  }

  public void setScanLimit(int scanLimit) {
    this.scanLimit = scanLimit;
  }
}
