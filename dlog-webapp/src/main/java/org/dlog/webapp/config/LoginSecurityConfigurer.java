package org.dlog.webapp.config;

import org.springframework.security.config.annotation.web.builders.HttpSecurity;

@FunctionalInterface
public interface LoginSecurityConfigurer {
  void configure(HttpSecurity http) throws Exception;
}
