# DLog Server: Configuration

Every setting of the server is a Spring Boot property. All their defaults live in one file,
`dlog-webapp/src/main/resources/application.properties`.

## How to pass a property

| Way | Example |
|---|---|
| Environment variable, the usual way with Docker | `MAINTENANCE_MAX_LOGS_SIZE="50 GB"` |
| Command-line argument | `--maintenance.max-logs-size="50 GB"` |
| Properties file | `SPRING_CONFIG_ADDITIONAL_LOCATION=/etc/dlog/application.properties` |

The name of an environment variable is the name of the property in upper case, with every dot and
dash turned into an underscore: `maintenance.max-logs-size` becomes `MAINTENANCE_MAX_LOGS_SIZE`.

The server reads its settings once, at startup. Restart the server after a change. With Docker:
`docker compose up -d --force-recreate app`.

Example: keep at most `50 GB` of stored logs, delete traces older than 30 days, and check every 30
seconds.

```yaml
services:
  app:
    # ... everything else as above
    environment:
      MAINTENANCE_MAX_LOGS_SIZE: "50 GB"
      MAINTENANCE_CLEANUP_MAXAGE_DAYS: "30"
      MAINTENANCE_CLEANUP_INTERVAL_SECONDS: "30"
```

## Profiles

`spring.profiles.active` names the active profiles. A deployment activates exactly one database
profile and exactly one login profile, for example `db-postgresql,login-database`.

| Kind | Profile | Selects |
|---|---|---|
| Database | `db-postgresql` | PostgreSQL |
| Database | `db-mariadb` | MariaDB or MySQL |
| Login | `login-database` | The users of the Web UI live in the DLog database |
| Login | `login-oidc` | The users log in through an OAuth 2.0/OIDC provider |

* Never activate both login profiles. The server fails during security-chain construction.
* Never leave the property unset in a deployment. The shipped default is the profile of a local
  developer machine, which cannot reach a database.
* The profiles of a local developer machine are described in
  [docs/running-backend-from-ide.md](docs/running-backend-from-ide.md).

## Property reference

The defaults are the values of the shipped `application.properties`.

### Settings a deployment sets itself

| Property | Environment variable | Default | Meaning |
|---|---|---|---|
| `spring.profiles.active` | `SPRING_PROFILES_ACTIVE` | `localdev-postgresql`, the profile of a local developer machine | The active profiles. A deployment activates one database profile and one login profile; see [Profiles](#profiles) |
| `spring.datasource.url`, `spring.datasource.username` and `spring.datasource.password` | `SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME` and `SPRING_DATASOURCE_PASSWORD` | None | The database connection |

Every property of the tables below has a default, which serves unless a deployment needs another
value.

### Log ingestion and persistence

| Property | Environment variable | Default | Meaning |
|---|---|---|---|
| `netty.server.port` | `NETTY_SERVER_PORT` | `4223` | TCP port on which the applications submit their log events |
| `logs-persist.shards` | `LOGS_PERSIST_SHARDS` | `4` | Number of persist workers. The trace ID decides which worker stores a trace, and every worker writes its own file shard |
| `logs-persist.max-batch` | `LOGS_PERSIST_MAX_BATCH` | `100` | Largest number of events which one persist worker persists in one batch |

### Storage and retention

| Property | Environment variable | Default | Meaning |
|---|---|---|---|
| `logdata.storage.base-path` | `LOGDATA_STORAGE_BASE_PATH` | `log-data` | Folder for the stored log lines, relative to the working directory. In the image it is `/home/java/log-data` |
| `logdata.storage.shard-max-size` | `LOGDATA_STORAGE_SHARD_MAX_SIZE` | `5 MB` | A file shard is closed when it reaches this size or when the UTC date changes |
| `logdata.storage.block-raw-size` | `LOGDATA_STORAGE_BLOCK_RAW_SIZE` | `1 MB` | Amount of uncompressed lines which makes one block. The lines of a block stay in memory until the block is written |
| `logdata.storage.block-max-pending-age-seconds` | `LOGDATA_STORAGE_BLOCK_MAX_PENDING_AGE_SECONDS` | `60` | A block is written when its oldest line is this old. The value bounds what a crash loses |
| `maintenance.max-logs-size` | `MAINTENANCE_MAX_LOGS_SIZE` | `10 GB` | Size cap of the stored log files |
| `maintenance.cleanup.maxage-days` | `MAINTENANCE_CLEANUP_MAXAGE_DAYS` | `45` | Age limit of the traces, in days |
| `maintenance.cleanup.interval-seconds` | `MAINTENANCE_CLEANUP_INTERVAL_SECONDS` | `60` | Delay between two runs of the clean-up task, in seconds |

Accepted values: the three sizes are greater than zero; their format is described under
[Value formats](#value-formats). The age limit is more than one day; the smallest usable value is 2.
The pending age is greater than zero. How these settings act is described in
[README-server-log-storage.md](README-server-log-storage.md).

### OIDC login

| Property | Environment variable | Default | Meaning |
|---|---|---|---|
| `dlog.security.oidc.group-claims` | `DLOG_SECURITY_OIDC_GROUP_CLAIMS` | `groups,cognito:groups,roles` | Comma-separated names of the claims which hold the groups or roles of the user. The profile `login-oidc` reads them |
| `spring.security.oauth2.client.registration.*` and `spring.security.oauth2.client.provider.*` | | None | The OIDC client registration |

### Web UI and HTTP

| Property | Environment variable | Default | Meaning |
|---|---|---|---|
| `server.port` | `SERVER_PORT` | `8080` | HTTP port of the Web UI |
| `server.compression.enabled` | | `true` | The responses are gzip-compressed |
| `server.forward-headers-strategy` | | `framework` | The server honors the `X-Forwarded-*` headers of a reverse proxy |
| `springdoc.swagger-ui.path` | | `/swagger-ui.html` | Address of the Swagger UI of the REST API |
| `management.endpoints.web.exposure.include` | | `env, scheduledtasks, health` | Actuator endpoints which are published. `/actuator/env` and `/actuator/scheduledtasks` need a login |
| `management.endpoint.health.show-details` | | `always` | `/actuator/health` also lists its components |
| `management.health.diskspace.threshold` | | `400000000` | `/actuator/health` reports `DOWN` when the free disk space is below this many bytes (400 MB) |
| `management.endpoint.env.show-values` | | `ALWAYS` | `/actuator/env` shows the values of the properties as they are, passwords included |
| `management.endpoint.metrics.enabled` | | `false` | The actuator endpoint `metrics` is off |
| `spring.task.scheduling.pool.size` | | `2` | Size of the scheduler which the clean-up task and the start-up calculation of the folder size share |
| `spring.mvc.converters.preferred-json-mapper` and `spring.gson.serialize-nulls` | | `gson` and `true` | The REST API is serialized by Gson, with `null` fields included |
| `logging.config` | | The packaged `log4j2.xml` | The logging configuration of the server. Point it to your own file to change what the server logs |

### Database connection

| Property | Environment variable | Default | Meaning |
|---|---|---|---|
| `spring.liquibase.change-log` | | `classpath:/db/changelog/db.changelog-master.yaml` | The Liquibase changelog which creates the schema |
| `spring.datasource.hikari.data-source-properties.[reWriteBatchedInserts]` | | `true` | Makes the PostgreSQL driver send a JDBC batch as one multi-row `INSERT` statement. The MariaDB driver does that without a property and ignores this one |

### Local development only

| Property | Environment variable | Default | Meaning |
|---|---|---|---|
| `dlog.localdev.admin.username` and `dlog.localdev.admin.password` | | `admin` and `pwd1` | The Web UI account which the backend creates at startup while the profile `localdev` is active |

## Database

One Liquibase script, `dlog-webapp/src/main/resources/db/changelog/changes/001.yaml`, creates the
whole schema when the server starts. Do not copy SQL files into the database container. The server
owns the schema.

The server bundles the JDBC drivers of PostgreSQL and of MariaDB. The JDBC URL selects the
database.

| Database | Profile | JDBC URL |
|---|---|---|
| PostgreSQL | `db-postgresql` | `jdbc:postgresql://<host>:5432/dlog` |
| MariaDB | `db-mariadb` | `jdbc:mariadb://<host>:3306/dlog` |
| MySQL | `db-mariadb` | `jdbc:mysql://<host>:3306/dlog`; the bundled MariaDB driver speaks both forms |

The database has to meet three conditions:

* It is empty. The script runs on an empty database only. DLog 3.0.0 does not upgrade the database
  of an earlier version: the server stops at startup with a message when the database holds the
  tables of one.
* The user of the server is allowed to create tables, indexes and constraints, and Liquibase's
  `DATABASECHANGELOG` tables.
* On PostgreSQL, that user is also allowed to create the `pg_trgm` extension.

DLog 3.0.0 does not read the log files of an earlier version either. Start it on a new
`logdata.storage.base-path` folder as well.

## Login

The server keeps authorization independent from the authentication provider. Activate exactly one
of the two login profiles.

### The `login-database` profile

Spring Security form login, backed by the DLog database.

* The migration creates the standard `users` and `authorities` tables of `JdbcUserDetailsManager`.
* A password is stored in the format of Spring Security's delegating password encoder: a prefix in
  braces, followed by the password. `{noop}` keeps the password as plain text. `{bcrypt}` is
  followed by a bcrypt hash of it.
* A role is one row in `authorities`.

The first user has to be created by hand, after the first start:

```sql
INSERT INTO users (username, password, enabled)
VALUES ('admin', '{noop}pwd1', true);
INSERT INTO authorities (username, authority)
VALUES ('admin', 'ROLE_ADMIN');
```

### The `login-oidc` profile

OAuth 2.0/OIDC browser login. Configure a client registration with the Spring Boot properties
`spring.security.oauth2.client.registration` and `spring.security.oauth2.client.provider`. The
login callback URL is `/login/oauth2/code/{registrationId}`. An example of a client registration
is in the [appendix](#example-an-oidc-client-registration-for-amazon-cognito).

### Roles

The whole Web UI is accessible to users granted `ROLE_ADMIN`. Two independent roles grant parts of
it:

| Role | Opens |
|---|---|
| `ROLE_ADMIN` | The whole Web UI |
| `ROLE_DLOG_READ` | The pages which read the stored logs |
| `ROLE_DLOG_CONFIGURE` | The **Own code packages** and **Credentials** pages, and `DELETE /api/traces` |

A user who reads and configures needs both DLog roles. The menu of a page offers only the pages
which the roles of the user open.

With `login-database`, grant a role by inserting it into `authorities`. With `login-oidc`, a claim
named in `dlog.security.oidc.group-claims` is mapped:

| The claim contains | The user gets |
|---|---|
| `ADMIN` or `ROLE_ADMIN` | `ROLE_ADMIN` |
| `DLOG_READ` or `ROLE_DLOG_READ` | `ROLE_DLOG_READ` |
| `DLOG_CONFIGURE` or `ROLE_DLOG_CONFIGURE` | `ROLE_DLOG_CONFIGURE` |

Prefer the DLog roles when the authentication provider allows granular permissions configuration
and the wide admin role would be inappropriate.

## Settings managed in the Web UI

Two settings live in the database instead of properties. Each has its page in the Web UI, and a
change applies at once.

### Ingestion credentials

The **Credentials** page (`/ingestion-credentials`) lists the credentials which allow an
application to submit logs. The page adds a credential, changes its password and deletes it.

* The page stores a password as `{bcrypt}` followed by a bcrypt hash of it.
* A credential which is inserted into the table directly follows the format of Spring Security's
  delegating password encoder, which the `users` table uses too. The prefix of a stored password
  names the algorithm which verifies it, and every algorithm which the encoder supports is
  accepted. `{noop}` stores the password as plain text.
* A client application submits its logs with the username and the password of a stored credential.
  The client holds them in its properties `dlog.server.user` and `dlog.server.password`; see
  [README-client.md](README-client.md).
* A credential which is added, changed or deleted applies to every connection which authenticates
  from then on. A connection which authenticated before stays open until it reconnects.
* A fresh installation stores no credential, so no application can submit logs until one is added.
* These credentials are separate from the accounts of the Web UI.

### Own code packages

The **Own code packages** page (`/own-code-packages`) holds the base packages of the own code of
the services which send their logs, one per line, for example `com.example.`.

* When the stack trace of an exception contains frames of these packages, the Web UI shows these
  frames as the filtered stack trace of the exception, next to the full one.
* The exception hash is always calculated from the whole stack trace. The packages do not affect
  which occurrences are grouped into one exception.
* A fresh installation has no own code packages.

## Appendix

### Value formats

A size is a plain byte count, or a number followed by `KB`, `MB` or `GB`. A space separates the
number from the unit, the unit is written in upper case, and the units are 1024-based. `50 GB` is
correct. `50GB` and `50 gb` are rejected.

### Example: an OIDC client registration for Amazon Cognito

A deployment backed by Amazon Cognito can be started with
`--spring.profiles.active=db-postgresql,login-oidc` and configured with:

```yaml
spring:
  security:
    oauth2:
      client:
        registration:
          cognito:
            provider: cognito
            client-id: ${DLOG_OIDC_CLIENT_ID}
            client-secret: ${DLOG_OIDC_CLIENT_SECRET}
            authorization-grant-type: authorization_code
            scope: openid,profile,email
        provider:
          cognito:
            issuer-uri: https://cognito-idp.<region>.amazonaws.com/<user-pool-id>
```

### JVM options

The image sets the JVM options through the `JAVA_TOOL_OPTIONS` environment variable:
`-XX:MaxRAMPercentage=40 -XX:MaxDirectMemorySize=256m`. Override the variable to apply other values.
[README-server-sizing-resources.md](README-server-sizing-resources.md) shows how to compute the
values for a deployment.

### DLog's own logs

DLog sends its own log events into itself. The Web UI shows what the backend logged under the
service name `dlog`. The events travel inside the process, without a network connection.

| Where the line is logged | Trace it belongs to |
|---|---|
| HTTP request to the Web UI | One trace per request, named `METHOD URI`, with the IP address of the request and the name of the user while the `login-database` profile is active |
| Invocation of the `@Scheduled` clean-up | One trace per invocation, named `Logs clean-up` |
| Any other thread | One trace per thread name, generated by the client. The index lists it only while `Show no traceId` is checked |

The threads which persist log events keep their events in the local log only. A line logged while
an event is persisted would be persisted again and log again, without end.

To switch this off, remove the `DLogAppender` from the logging configuration of the server: the
packaged `log4j2.xml`, or the file which the `logging.config` property points to.
