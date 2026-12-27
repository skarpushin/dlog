# End-to-End Tests

The `dlog-e2e` Maven module exercises the DLog client, server, persistence, authentication and
browser UI end to end. It starts disposable MariaDB, PostgreSQL, Keycloak and Chrome containers, so
no external service has to be configured and no browser has to be installed.

Run the suite from the root of the repository with Java 17 or newer, Maven and a running Docker
environment:

```text
mvn -pl dlog-e2e -am test
```

The MariaDB scenario authenticates through the user tables of the DLog database. The PostgreSQL
scenario signs in through the disposable OIDC realm in Keycloak.

Both scenarios end with the own logs of the server: each sends an index page request that fails,
opens the trace of that request and checks that the page shows the error that the backend logged
for it.

`DLogOwnFailureRecordsLog4j2Test` needs no container. On the same Log4j2-only classpath it checks
that the records DLog writes about a failed action, the ones of `LogSpanRunner` and of a
`@DLogTrace` method, carry the exception: Log4j2 does not take a throwable for the cause of a
record when the fluent logging call gets it as an argument.

The `dlog-e2e-logback` module proves the Logback client appender (`DLogAppenderLogback`), which the
applications use whose SLF4J backend is Logback, the default of Spring Boot. The module binds SLF4J
to Logback only (the classpath of `dlog-e2e` has to stay Log4j2-only). It logs through a real
`LoggerContext` over the Netty pipeline to a real server and verifies that the message, the level,
the context of the MDC and the chain of exceptions land in the database and in the files of the line
storage. It starts a disposable MariaDB container only:

```text
mvn -pl dlog-e2e-logback -am test
```
