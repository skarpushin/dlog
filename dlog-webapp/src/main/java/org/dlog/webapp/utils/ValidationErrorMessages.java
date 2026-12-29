package org.dlog.webapp.utils;

import java.util.Locale;
import java.util.stream.Collectors;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.summerb.i18n.I18nUtils;
import org.summerb.validation.ValidationException;

/**
 * Builds the text which a page shows for the errors of a rejected input: the message of every
 * error, in the locale of the current request.
 */
public final class ValidationErrorMessages {

  private ValidationErrorMessages() {}

  /**
   * @return the localized message of every error of the given exception, distinct and separated by
   *     spaces
   */
  public static String messagesOf(ValidationException e, MessageSource messageSource) {
    Locale locale = LocaleContextHolder.getLocale();
    return e.getErrors().stream()
        .map(error -> I18nUtils.buildMessage(error, messageSource, locale))
        .distinct()
        .collect(Collectors.joining(" "));
  }
}
