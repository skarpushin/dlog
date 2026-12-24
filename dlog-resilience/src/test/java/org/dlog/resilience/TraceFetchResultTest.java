package org.dlog.resilience;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

class TraceFetchResultTest {

  @Test
  void builderAssemblesTheOutcome() {
    // Given: nothing but a builder
    TraceFetchResult.Builder builder = new TraceFetchResult.Builder();

    // When: the status and the error message are set on it
    TraceFetchResult result =
        builder.status(TraceFetchResult.Status.ERROR).errorMessage("HTTP 500").build();

    // Then: the assembled outcome carries both
    assertEquals(TraceFetchResult.Status.ERROR, result.getStatus());
    assertEquals("HTTP 500", result.getErrorMessage());
  }

  @Test
  void outcomeWithoutErrorMessageCarriesNull() {
    // Given: a builder which has only the status set
    // When: the outcome is built
    TraceFetchResult result =
        new TraceFetchResult.Builder().status(TraceFetchResult.Status.FOUND).build();

    // Then: it carries its status and no error message
    assertEquals(TraceFetchResult.Status.FOUND, result.getStatus());
    assertNull(result.getErrorMessage());
  }
}
