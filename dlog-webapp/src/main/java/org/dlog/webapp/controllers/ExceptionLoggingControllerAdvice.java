package org.dlog.webapp.controllers;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.springframework.web.servlet.mvc.annotation.ResponseStatusExceptionResolver;
import org.springframework.web.servlet.mvc.support.DefaultHandlerExceptionResolver;

/**
 * Logs every exception that escapes a controller of the WebUI with its full cause chain, so that
 * services and controllers below them can let exceptions propagate instead of logging them.
 */
@ControllerAdvice
public class ExceptionLoggingControllerAdvice {
  private static final Logger log = LoggerFactory.getLogger(ExceptionLoggingControllerAdvice.class);

  /**
   * Resolvers answering the exceptions Spring MVC defines itself (unknown URL, unsupported method)
   * the same way a dispatcher without this advice answers them.
   */
  private static final List<HandlerExceptionResolver> SPRING_MVC_RESOLVERS =
      List.of(new ResponseStatusExceptionResolver(), new DefaultHandlerExceptionResolver());

  /**
   * Answers an exception that escaped a controller. A request Spring MVC rejects itself keeps its
   * usual answer (404, 405, 400...), an access denied by Spring Security is handed over to it, and
   * any other exception is logged and answered with a 500 by Spring Boot's standard error handling.
   */
  @ExceptionHandler(Exception.class)
  public void unhandledException(
      HttpServletRequest request, HttpServletResponse response, Exception exception)
      throws Exception {
    String method = request.getMethod();
    String uri = request.getRequestURI();
    if (exception instanceof AccessDeniedException
        || exception instanceof AuthenticationException) {
      // Rethrown as the same object, so that Spring Security answers it with 403 or a login
      // redirect
      throw exception;
    }
    if (isAnsweredBySpringMvc(request, response, exception)) {
      log.debug("Request {} {} failed", method, uri, exception);
      return;
    }
    if (response.isCommitted()) {
      // The response is already on its way, most likely the client went away meanwhile
      log.debug("Request {} {} failed after its response was committed", method, uri, exception);
      return;
    }
    log.error("Request {} {} failed", method, uri, exception);
    response.sendError(HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
  }

  /**
   * @return true when one of {@link #SPRING_MVC_RESOLVERS} answered the exception
   */
  private static boolean isAnsweredBySpringMvc(
      HttpServletRequest request, HttpServletResponse response, Exception exception) {
    for (HandlerExceptionResolver resolver : SPRING_MVC_RESOLVERS) {
      if (resolver.resolveException(request, response, null, exception) != null) {
        return true;
      }
    }
    return false;
  }
}
