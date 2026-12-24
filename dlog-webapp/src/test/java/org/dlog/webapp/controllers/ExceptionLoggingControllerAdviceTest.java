package org.dlog.webapp.controllers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.dlog.webapp.MvcActions;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.summerb.utils.exceptions.ExceptionUtils;

class ExceptionLoggingControllerAdviceTest {

  @Test
  void exceptionFromControllerIsAnsweredWith500() throws Exception {
    MvcActions mvc = MvcActions.standalone(new FailingController());

    mvc.get("/fail");

    assertEquals(500, mvc.status());
  }

  @Test
  void requestSpringMvcRejectsKeepsItsUsualAnswer() throws Exception {
    MvcActions mvc = MvcActions.standalone(new FailingController());

    mvc.get("/unknown-url");

    assertEquals(404, mvc.status());
  }

  @Test
  void accessDeniedIsLeftToSpringSecurity() {
    MvcActions mvc = MvcActions.standalone(new AccessDeniedController());

    // No security filter is installed here, so the exception reaches the caller untouched
    Exception exception = assertThrows(Exception.class, () -> mvc.get("/denied"));

    assertNotNull(ExceptionUtils.findExceptionOfType(exception, AccessDeniedException.class));
  }

  @RestController
  private static final class FailingController {

    @GetMapping("/fail")
    public String fail() {
      throw new IllegalStateException("storage is unreachable");
    }
  }

  @RestController
  private static final class AccessDeniedController {

    @GetMapping("/denied")
    public String denied() {
      throw new AccessDeniedException("not allowed");
    }
  }
}
