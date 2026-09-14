package org.dlog.client.appender.log4j2;

import org.springframework.boot.context.event.ApplicationFailedEvent;
import org.springframework.context.ApplicationListener;

public class DLogCloserOnApplicationStartFailure
    implements ApplicationListener<ApplicationFailedEvent>, Runnable {
  @Override
  public void onApplicationEvent(ApplicationFailedEvent event) {
    new Thread(this).start();
  }

  @Override
  public void run() {
    try {
      System.err.println(
          "Got ApplicationFailedEvent. Scheduling DLog clean-up, while letting it to submit events to server first");
      Thread.sleep(5000);
      System.exit(-1);
    } catch (InterruptedException ignored) {
      System.err.println("DLogCloserOnApplicationStartFailure interrupted");
    }
  }
}
