package org.dlog.webapp.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.context.MessageSource;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.support.ReloadableResourceBundleMessageSource;
import org.springframework.core.env.Environment;
import org.springframework.web.servlet.LocaleContextResolver;
import org.springframework.web.servlet.i18n.FixedLocaleResolver;
import org.summerb.utils.spring.MessageSourceExposableImpl;
import org.summerb.webappboilerplate.utils.ExceptionTranslatorSimplifiedCurrentRequestImpl;
import org.summerb.webappboilerplate.utils.exceptions.translator.ExceptionTranslator;
import org.summerb.webappboilerplate.utils.exceptions.translator.ExceptionTranslatorLegacyImpl;
import org.summerb.webappboilerplate.utils.exceptions.translator.ExceptionTranslatorSimplified;

@Configuration
public class CommonBeansConfig {

  @Bean
  Gson gson() {
    GsonBuilder builder = new GsonBuilder();
    // NOTE: A placeholders for custom adapters... I.e.:
    // builder.registerTypeAdapter(LocalDateTime.class, new LocalDateTimeAdapter());
    return builder.create();
  }

  @Bean
  ExceptionTranslator exceptionTranslator(MessageSource messageSource) {
    return new ExceptionTranslatorLegacyImpl(messageSource);
  }

  @Bean
  ExceptionTranslatorSimplified exceptionTranslatorSimplified() {
    return new ExceptionTranslatorSimplifiedCurrentRequestImpl();
  }

  @Bean
  LocaleContextResolver localeContextResolver() {
    return new FixedLocaleResolver();
  }

  @Bean
  MessageSource messageSource() {
    ReloadableResourceBundleMessageSource messageSource = new MessageSourceExposableImpl();
    messageSource.setBasenames(
        "classpath:messages",
        "classpath:summerb-easycrud-messages",
        "classpath:summerb-security-messages",
        "classpath:summerb-i18n-messages",
        "classpath:summerb-users-messages",
        "classpath:summerb-validation-messages",
        "classpath:org/springframework/security/messages");
    messageSource.setDefaultEncoding("UTF-8");
    return messageSource;
  }

  @Bean
  Map<String, String> externalEndpointsLocations(Environment env) {
    return buildExternalEndpointsLocationsMap(env);
  }

  public static final List<String> EXTERNAL_ENDPOINTS_LOCATIONS_PROPERTY_NAMES =
      List.of("spring.datasource.url");

  public static Map<String, String> buildExternalEndpointsLocationsMap(Environment env) {
    return EXTERNAL_ENDPOINTS_LOCATIONS_PROPERTY_NAMES.stream()
        .collect(Collectors.toMap(k -> k, v -> env.getProperty(v, "missing")));
  }
}
