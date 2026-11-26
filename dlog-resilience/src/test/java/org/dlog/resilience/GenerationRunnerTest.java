package org.dlog.resilience;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class GenerationRunnerTest {

  @Test
  void eventPacerAddsRandomPausesUpToTheConfiguredDelay() {
    GeneratorConfig config = new GeneratorConfig();
    assertEquals(4, config.getEventDelayMillis());
    Runnable pacer = new GenerationRunner(config).newEventPacer(new GenerationControl(0, 0));
    long startedAt = System.currentTimeMillis();
    for (int i = 0; i < 200; i++) {
      pacer.run();
    }
    long elapsed = System.currentTimeMillis() - startedAt;
    // 200 uniform 0..4 ms pauses average 2 ms each (~400 ms expected); the generous bounds keep
    // the test stable under coarse sleep granularity and slow machines
    assertTrue(elapsed >= 150, "expected ~400 ms of pacing, took " + elapsed + " ms");
    assertTrue(elapsed < 10_000, "pacing is out of control, took " + elapsed + " ms");
  }

  @Test
  void zeroDelayDisablesPacing() {
    GeneratorConfig config = GeneratorConfig.parse(new String[] {"--event-delay-millis=0"});
    config.validate();
    Runnable pacer = new GenerationRunner(config).newEventPacer(new GenerationControl(0, 0));
    long startedAt = System.currentTimeMillis();
    for (int i = 0; i < 500; i++) {
      pacer.run();
    }
    long elapsed = System.currentTimeMillis() - startedAt;
    assertTrue(elapsed < 250, "full speed pacer must not sleep, took " + elapsed + " ms");
  }

  @Test
  void pacerSkipsPausesOnceStopIsRequested() {
    GenerationControl control = new GenerationControl(0, 0);
    control.requestStop();
    Runnable pacer = new GenerationRunner(new GeneratorConfig()).newEventPacer(control);
    long startedAt = System.currentTimeMillis();
    for (int i = 0; i < 200; i++) {
      pacer.run();
    }
    long elapsed = System.currentTimeMillis() - startedAt;
    assertTrue(elapsed < 250, "pacer must not sleep after stop, took " + elapsed + " ms");
  }
}
