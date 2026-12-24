package org.dlog.webapp;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.security.servlet.UserDetailsServiceAutoConfiguration;

// === MVP
// TBD: Add pagination to logs list

// --- Post MVP
// Adjust timeZone of displayed timestamps

// Add log export ability to csv

// Fix order of log lines by timestamp

// Archive large logs

// Add user login via LDAP or even better Auth Service.

// Include DLog own logs into all logs

// --- BTL
// Add limits for services - i.e. do not allow to push more than N GB of logs per day

// Add all possible filters to Index page

// Add log contents display settings (columns, order)

// Add graceful tear-down logic - have an API endpoint for signalling that application needs
//  to stop processing messages AND add entry point that can indicate whether or not all background
//  handling has finished

// Come to a conclusion -- what do we do when events order doesn't match their timestamps??

// Add balancing logic so that traces are processed by group of processors, where each trace
//  is bound to particular processor. I guess we need to treat TraceId as big number and we need to
//  divide it by number of processors and that's how we identify processor

// Cool UI with more features based on Angular

// Add files cleanup - remove them if no record in db. And remove DB entries if files are
//  missing

/**
 * Starts the application. The controllers and their advices are found by the component scan of this
 * package; every other bean is registered in a configuration class of the configuration package.
 */
@SpringBootApplication(exclude = UserDetailsServiceAutoConfiguration.class)
public class DLogWebApp {

  public static void main(String[] args) {
    SpringApplication.run(DLogWebApp.class, args);
  }
}
