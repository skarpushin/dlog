# DLog end-to-end tests

This Maven module exercises the DLog client, server, persistence, authentication, and browser UI.
It starts disposable MariaDB, PostgreSQL, Keycloak, and Chrome containers; no external service
configuration or preinstalled browser is needed.

Run the suite from the repository root with Java 17+, Maven, and a running Docker environment:

```text
mvn -pl dlog-e2e -am test
```

The MariaDB scenario authenticates with the DLog database user tables. The PostgreSQL scenario logs
in through the disposable OIDC realm in Keycloak.