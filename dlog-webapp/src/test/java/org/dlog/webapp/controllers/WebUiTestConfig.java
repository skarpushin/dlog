package org.dlog.webapp.controllers;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.handler.HandlerMappingIntrospector;
import org.thymeleaf.spring6.SpringTemplateEngine;
import org.thymeleaf.spring6.view.ThymeleafViewResolver;
import org.thymeleaf.templatemode.TemplateMode;
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver;

/**
 * Registers what a test of a page needs around the controller under test: the advices of the WebUI
 * and its templates, so that a response carries the page a user would see. The configuration class
 * of the test extends it and registers the controller with the collaborators it needs, for example
 * a mocked settings component.
 */
@Configuration(proxyBeanMethods = false)
class WebUiTestConfig {

  @Bean
  BaseControllerAdvice baseControllerAdvice() {
    return new BaseControllerAdvice();
  }

  @Bean
  SpringTemplateEngine templateEngine() {
    ClassLoaderTemplateResolver templateResolver = new ClassLoaderTemplateResolver();
    templateResolver.setPrefix("templates/");
    templateResolver.setSuffix(".html");
    templateResolver.setTemplateMode(TemplateMode.HTML);
    templateResolver.setCacheable(false);
    SpringTemplateEngine ret = new SpringTemplateEngine();
    ret.setTemplateResolver(templateResolver);
    return ret;
  }

  @Bean
  ThymeleafViewResolver viewResolver(SpringTemplateEngine templateEngine) {
    ThymeleafViewResolver ret = new ThymeleafViewResolver();
    ret.setTemplateEngine(templateEngine);
    return ret;
  }

  /**
   * Registers the same bean as {@link SecurityConfigTest}, which explains why Spring Security needs
   * it.
   */
  @Bean
  static HandlerMappingIntrospector mvcHandlerMappingIntrospector() {
    return new HandlerMappingIntrospector();
  }
}
