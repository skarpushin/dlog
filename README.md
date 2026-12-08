# Distributed Logging

This project has a very simplistic and opinionated view on how distributed logging (and some level of observability)
can be implemented in microservice-based software solution.

It follows K.I.S.S. (Keep It Simple Stupid) path. No extra functionality, only bare minimum to find and view logs. While
looking at its WebUI you can see how rough on the edges it is, but you might actually appreciate it :-) as it gives you
quick and easy access to logs, no BS.

## Primary goals

* Provide Developer/Support team with a convenient way to find logs related to some particular incident or request
    * Use case 1: User sends screenshot with an error and you want to find logs related to that particular error
    * Use case 2: User complains about an error, but cannot provide any screenshots or messages for reference
    * Use case 3: Developers needs to investigate odd behavior regarding workflows that span multiple
      microservices/applications
* Must be
    * Just enough to troubleshoot intranet Business Applications
    * Significantly cheaper than ELK, NewRelic, Grafana Loki and similar things in terms of Development and Operations
        * *as a trade-off: it doesn't have to be suitable for "Internet Scale" applications or have all possible "bells
          and whistles"*

## How it works

* Application ...
    * ... will read headers of incoming HTTP requests and inherit provided Trace ID if any
    * ... can define 1 or more (optional) nested Spans as needed for detail troubleshooting
    * ... sends logs to Distributed Log Server (asynchronously, custom Netty-based impl)
* In addition to usual information, each Log can be enriched with:
    * Action (which HTTP command was invoked by user or background scheduler)
    * User
    * Client IP
    * Microservice Name & Version
    * Node/Pod Name & IP
* DLog Web App processes reported logs and
    * Store simple logs index in the DB
    * Store logs contents on disk (compressed)
    * Provide Web UI for navigating logs and reading logs contents

## Platforms support

As of now it has facilities only for **Java + Spring** applications.

Both major logging backends are supported for event delivery: **Log4j2** (the `DLogAppender` plugin) and
**Logback** (the default Spring Boot logging stack, the `DLogAppenderLogback` appender). Both share the same
async batching dispatch core and expose the same configuration fields; only the logging configuration file
differs (see **Client Java Spring Applications**).

## Project modules

| Module | Purpose |
|---|---|
| `dlog-client` | Client library that Java Spring applications embed to send logs to a DLog server (see **Client Java Spring Applications**) |
| `dlog-shared` | Shared code/APIs for Distributed Logging |
| `dlog-bom` | Bill of Materials - import it into `dependencyManagement` to align all DLog client artifacts to one version (see **Client Java Spring Applications**) |
| `dlog-webapp` | DLog backend and WebUI that stores and serves the logs (see **DLog Backend and WebUI installation / configuration**) |
| `dlog-resilience` | Command-line executable JAR for resilience and throughput testing (see **Resilience testing**) |
| `dlog-e2e` | End-to-end tests of client, server, persistence, authentication and UI (see **End-to-end tests**) |
| `dlog-e2e-logback` | End-to-end test of the Logback client appender against a real server (see **End-to-end tests**) |
| `run-dlog-locally` | Scripts and Docker stack to run DLog locally (see **Running DLog locally with Docker**) |

# Running DLog locally with Docker

The `run-dlog-locally` folder contains everything needed to run DLog locally with Docker:

- a Docker image with the DLog backend (`dlog-webapp` packaged as `app.jar`),
- a `docker compose` stack with PostgreSQL (data storage + DB-based login),
- scripts to (re)build and (re)deploy, and to send logs from a client.

## Prerequisites

- JDK 17
- Maven (only to build the jars)
- Docker with the `docker compose` plugin
- curl (used by the deploy script to wait for the app)

## Quick start

```bash
cd run-dlog-locally
./rebuild-and-redeploy.sh
```

The script:

1. builds `dlog-webapp/target/app.jar` and `dlog-resilience/target/dlog-resilience.jar` with Maven (`-Papp-jar -Dskip.unit.tests=true`),
2. copies `app.jar` into `inputs/` (the docker build context),
3. builds the docker image and starts the stack (`app` + `db`),
4. waits until the web app reports healthy,
5. ensures a local admin user exists in the database.

Open the web app in a browser:

- URL: `http://localhost:8080/`
- Login: `admin` / `pwd1`

## Send logs from a client

```bash
cd run-dlog-locally
./run-client.sh --traces 20 --max-events 50
```

The tool generates random traces and submits them through the real logging
pipeline to the ingestion endpoint (`localhost:4223`, user `client` / `123`).
Any extra arguments are passed through to the `dlog-resilience` tool, for
example `--threads 8` or `--duration-hours 0.1`. Then log in to the web app and
watch the traces appear.

## Verify that everything sent reached the server

The generated traces are recorded into a reference file
(`dlog-resilience-reference.jsonl` by default). After the client run finishes,
compare that reference with what the server actually stored:

```bash
java -jar ../dlog-resilience/target/dlog-resilience.jar verify
```

The tool logs into the web UI (`http://localhost:8080`, `admin` / `pwd1` by
default), compares every referenced trace with the server data and exits with
code 0 when nothing was lost or altered. See **Resilience testing** above for
all parameters and what the summary counters mean.

## Measure throughput

The client tool's `throughput` mode finds the maximum rate the whole pipeline
absorbs without discarding events and stops by itself (`--duration-hours` is
only a safety bound):

```bash
cd run-dlog-locally
./run-client.sh throughput --threads 8 --max-message-bytes 256 --start-rate-eps 5000
```

Reference data goes to `dlog-throughput-reference.jsonl` by default. For
reference numbers, the exact measurement command and how to compare rates
between runs, see **Throughput notes** below.

## Stack details

| What | Where |
|---|---|
| Web app | `http://localhost:8080` (container port 8080) |
| Log ingestion | `localhost:4223` (Netty, config: `inputs/netty-config.json`) |
| PostgreSQL | `localhost:9002` (user `dlog` / `pwd1`, db `dlog`) |

The app connects to the database with profiles `db-postgresql,login-database`
(SQL data storage + DB-based authentication). The `users`/`authorities` tables
are created by Liquibase on first startup; the deploy script seeds the `admin`
user afterwards.

## Configuration overrides

Set these environment variables (or put them into a `.env` file next to
`docker-compose.yml`) to change defaults:

| Variable | Default | Meaning |
|---|---|---|
| `HOST_UID` | your uid | UID of the `java` user inside the image |
| `HOST_WEB_PORT` | `8080` | host port for the web app |
| `HOST_INGEST_PORT` | `4223` | host port for log ingestion |
| `HOST_DB_PORT` | `9002` | host port for PostgreSQL |
| `DLOG_DB_PASSWORD` | `pwd1` | PostgreSQL password for user `dlog` |

Note that `inputs/netty-config.json` (the log-ingestion config) is baked into the image at
build time: to change ingestion settings locally, edit that file and re-run
`rebuild-and-redeploy.sh`, or mount an alternative config as described in
**Deploying from the Docker Hub image** below.

## Lifecycle commands

Run from this folder (`run-dlog-locally`):

```bash
docker compose logs -f app     # tail web app logs
docker compose ps              # status
docker compose down            # stop, keep data
docker compose down -v         # stop and wipe all data (DB + stored logs)
docker compose up -d           # start again without rebuilding
./rebuild-and-redeploy.sh --skip-maven  # rebuild image only (reuses built jars)
```

## Troubleshooting

- **Stale jar errors**: the deploy script verifies that `app.jar` contains the
  PostgreSQL driver; if not, run without `--skip-maven`.
- **Port conflicts**: change `HOST_WEB_PORT` / `HOST_INGEST_PORT` /
  `HOST_DB_PORT` and re-run the deploy script (note `run-client.sh` uses
  `HOST_INGEST_PORT` too).
- **App fails to start**: check `docker compose logs app`.
- **`app.jar` inside image is read-only**: by design (`chmod 0500`); log data is
  written to the `log-data` volume.

## Deploying from the Docker Hub image

The DLog WebUI image is published to Docker Hub (`skarpushin/dlog`) - you don't have to build
it yourself. It contains the backend only; PostgreSQL runs as a separate `postgres` container.
Point a `docker-compose.yml` at the published image:

```yaml
services:
  db:
    image: postgres:17-alpine
    environment:
      TZ: UTC
      POSTGRES_DB: dlog
      POSTGRES_USER: dlog
      POSTGRES_PASSWORD: pwd1
    volumes:
      - db_data:/var/lib/postgresql/data
    healthcheck:
      test: ["CMD-SHELL", "pg_isready -U dlog -d dlog"]
      interval: 5s
      timeout: 5s
      retries: 20

  app:
    image: skarpushin/dlog:<version>
    depends_on:
      db:
        condition: service_healthy
    environment:
      TZ: UTC
      SPRING_PROFILES_ACTIVE: db-postgresql,login-database
      SPRING_DATASOURCE_URL: jdbc:postgresql://db:5432/dlog
      SPRING_DATASOURCE_USERNAME: dlog
      SPRING_DATASOURCE_PASSWORD: pwd1
    ports:
      - "8080:8080"   # Web UI
      - "4223:4223"   # log ingestion
    volumes:
      - log_data:/home/java/log-data   # stored (compressed) logs

volumes:
  db_data:
  log_data:
```

```bash
docker pull skarpushin/dlog:<version>
docker compose up -d
```

Notes:

* pick `<version>` from https://hub.docker.com/r/skarpushin/dlog/tags; `latest` tracks the
  newest release
* the database schema (`users`/`authorities`, log index tables) is created by Liquibase on
  first startup; to log in with `login-database` you then need to seed an admin user the same
  way `rebuild-and-redeploy.sh` does (`INSERT INTO users ... / authorities ...`), or use the
  `login-oidc` profile instead (see **DLog Backend and WebUI installation / configuration**)
* the image runs as a non-root `java` user (uid 1000); log data goes to the `log-data` volume
* how the image is built and published: see `run-dlog-locally/DEVOPS-DOCKERHUB.md`

### Customizing the log ingestion config (netty-config.json)

The published image ships with a default log-ingestion config baked in at
`/home/java/netty-config.json`: the ingestion server listens on port `4223` and accepts the
demo ingestion user `client` / `123` (the same credentials the local stack uses, see
**Send logs from a client**). Change these before exposing port `4223` - anyone holding the
baked-in demo credentials can submit logs into your deployment. The file format is described
in **Ingestion server configuration**.

Two ways to customize it - pick one:

1. **Mount your own file over the baked-in one** (simplest, no environment variables needed):

   ```yaml
   services:
     app:
       # ... everything else as above
       volumes:
         - log_data:/home/java/log-data
         - ./netty-config.json:/home/java/netty-config.json:ro
   ```

2. **Mount it anywhere and point the application at it** with the
   `NETTY_SERVER_CONFIG_FILELOCATION` environment variable (Spring Boot relaxed binding for
   the `netty.server.config.file-location` property):

   ```yaml
   services:
     app:
       # ... everything else as above
       environment:
         NETTY_SERVER_CONFIG_FILELOCATION: /config/netty-config.json
       volumes:
         - ./netty-config.json:/config/netty-config.json:ro
   ```

The config file is read once at application startup, so restart the container after changing
it (`docker compose up -d --force-recreate app`). When the file is missing or malformed the
startup behavior is described in **Ingestion server configuration**.

# DLog Backend and WebUI installation / configuration

## Login profile

DLog Web App keeps authorization independent from the authentication provider. Activate exactly one
of the following Spring profiles when running the application:

The whole WebUI is accessible to users granted either `ROLE_ADMIN` or `ROLE_DLOG`. Prefer the
dedicated `ROLE_DLOG` when the authentication provider allows granular permissions configuration
and the wide admin role would be inappropriate.

* `login-database` - Spring Security form login backed by the DLog database. The database upgrade
  creates the standard `users` and `authorities` tables used by `JdbcUserDetailsManager`. Store
  passwords using the delegating password encoder format (for example, `{bcrypt}...`) and grant
  access by inserting `ROLE_ADMIN` (or the more granular `ROLE_DLOG`) into `authorities`.
* `login-oidc` - OAuth 2.0/OIDC browser login. Configure a client registration using Spring Boot's
  `spring.security.oauth2.client.registration` and `spring.security.oauth2.client.provider` properties.
  The login callback URL is `/login/oauth2/code/{registrationId}`. Claims named `groups`,
  `cognito:groups`, or `roles` containing `ADMIN` or `ROLE_ADMIN` are mapped to `ROLE_ADMIN`;
  claims containing `DLOG` or `ROLE_DLOG` are mapped to `ROLE_DLOG`.

For example, an OIDC deployment backed by Amazon Cognito can be started with:

```text
--spring.profiles.active=secrets,login-oidc
```

and configured with:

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

Do not activate both login profiles. The application fails during security-chain construction if
more than one login configuration is active.

### Using Amazon Cognito (AWS) as the OIDC provider

An Amazon Cognito user pool can act as the OIDC provider, so that the same people who use the AWS
Console to access and configure AWS services can also access DLog WebUI - governed by a Cognito
group rather than the wide admin role:

1. Create (or reuse) a Cognito user pool in the region where you run DLog and add a hosted UI
   domain to it.
2. Create a user pool group for DLog users. Members of the `DLOG` group (case-insensitive;
   `ROLE_DLOG` is accepted too) are granted `ROLE_DLOG` and can use the whole WebUI; the group
   names `ADMIN` and `ROLE_ADMIN` grant `ROLE_ADMIN` instead. Any other group name grants no DLog
   role.
3. Add the people who should get DLog access as users of the pool and make them members of that
   group. Cognito users are separate from AWS Console identities (IAM or IAM Identity Center
   users), so grant DLog access to the same people who administer your AWS account; when Console
   access is managed with AWS IAM Identity Center, it can be federated with the pool so engineers
   sign in to both with the same credentials - see the next section.
4. Create a confidential app client with a client secret, the `Authorization code grant` flow and
   the `openid`, `profile` and `email` scopes. Register the DLog callback URL
   `https://<dlog-host>/login/oauth2/code/cognito` as an allowed callback URL - the last path
   segment must match the `cognito` registration id in the YAML above; plain `http://localhost:...`
   is allowed for local trials.

Then start the application with the `login-oidc` profile and the configuration shown above. The
user pool issuer URI has the form `https://cognito-idp.<region>.amazonaws.com/<user-pool-id>`.
Group membership is read from the `cognito:groups` claim which Cognito adds to the ID token; the
claim names to inspect are configurable with the `dlog.security.oidc.group-claims` property
(default `groups,cognito:groups,roles`) - add a custom claim name there if your identity provider
carries group membership in a different claim.

### Using AWS IAM Identity Center as the identity source

AWS IAM Identity Center (formerly AWS SSO) cannot serve as the OIDC provider the same way Cognito
does: it does not act as an OIDC issuer for custom web applications. Its application federation is
SAML 2.0 based, and the OAuth 2.0/OIDC endpoints it exposes are intended for AWS-managed clients
(AWS CLI, SDKs and similar tools), which obtain scoped access tokens to call AWS APIs on behalf of
a user - not ID tokens for browser sign-in. The supported setup keeps Cognito as the OIDC provider
configured above and federates IAM Identity Center into the pool as a SAML identity provider, so
engineers sign in to DLog with the same credentials they use for the AWS access portal:

1. Complete the Cognito-side preparation from the previous section: user pool with a hosted UI
   domain, the `DLOG` group and a confidential app client with the DLog callback URL.
2. In IAM Identity Center, add the application: open Applications, the Customer managed tab and
   choose Add application, "I have an application I want to set up", SAML 2.0. Download the IAM
   Identity Center SAML metadata file shown on the application configuration page and provide
   Cognito's service provider values as the application metadata: the ACS URL
   `https://<domain-prefix>.auth.<region>.amazoncognito.com/saml2/idpresponse` and the
   application SAML audience `urn:amazon:cognito:sp:<user-pool-id>`.
3. Assign the users and groups who may use DLog to that application (Assigned users). This
   assignment is what limits who can sign in: IAM Identity Center application attribute mappings
   cover user attributes such as `email`, not group names, so group membership cannot be passed
   to the pool through the assertion.
4. In the Cognito pool, add an identity provider of type SAML using the downloaded IAM Identity
   Center metadata, map the SAML `email` attribute to the pool `email` attribute and allow the
   new provider in the app client (Allowed identity providers).

Users then sign in to DLog through the Cognito hosted UI and are redirected to their IAM Identity
Center sign-in page. Cognito creates their pool profile at the first sign-in; add that profile to
the `DLOG` group and the `cognito:groups` claim of the ID token carries it - DLog then grants
`ROLE_DLOG` (or `ROLE_ADMIN` for the `ADMIN`/`ROLE_ADMIN` group names) without any change to the
configuration above.

## Database profile

The database schema is managed by Liquibase. Migrations are stored in
`dlog-webapp/src/main/resources/db/changelog/db.changelog-master.yaml` and are applied automatically
when the application starts. Do not copy the old SQL files into the database container: the
application, rather than the database image, owns schema upgrades.

Configure the database with the normal Spring Boot datasource properties. The JDBC URL selects the
database used by Liquibase; the application includes MariaDB and PostgreSQL JDBC drivers. Activate
the matching data-access profile as well:

* `db-mariadb` - MariaDB/MySQL-compatible DB.
* `db-postgresql` - PostgreSQL-compatible DB.

For example, a PostgreSQL deployment can use:

```properties
spring.profiles.active=db-postgresql,login-oidc
spring.datasource.url=jdbc:postgresql://db.example/dlog
spring.datasource.username=dlog
spring.datasource.password=${DLOG_DB_PASSWORD}
spring.liquibase.change-log=classpath:/db/changelog/db.changelog-master.yaml
```

For a fresh installation, create an empty database and grant the application user permission to
create tables, indexes, constraints, and Liquibase's `DATABASECHANGELOG` tables. The initial
changelog creates the complete schema and all indexes and constraints, when the application starts.
If a database contains an earlier development schema, recreate it as an empty database before
starting this version; this changelog does not provide migrations from those schemas.

## Other configuration

### Logs storage, clean-up and retention

Log message text is stored as one gzip-compressed JSONL file per trace under
`logdata.storage.base-path` (default `log-data`); the database keeps the span rows and exception
tables that the Web UI queries.

A scheduled task runs every `maintenance.cleanup.interval-seconds` seconds (code default `60`,
shipped `application.properties` sets the same value) and applies two clean-up passes:

* **Size pass** - while the storage folder occupies more than `maintenance.max-logs-size`, the
  oldest traces are deleted until the folder is back under the limit. The value is a human-readable
  size: a plain byte count or `KB`/`MB`/`GB` (1024-based). The property is required (no code
  default); the shipped `application.properties` sets `10 GB`.
* **Age pass** - traces whose root span finished more than `maintenance.cleanup.maxage-days` days
  ago are deleted. The code default is 45 days; the startup check rejects values below 1 day.

Both passes delete whole traces: all span rows of the trace, its exception instance rows and its
stored log file(s). They are built to keep up with ingestion: traces are deleted in batched pages
of 500 with a single `DELETE` query per table per page, the size pass starts from the cached
folder size (re-calculated every 5 minutes, see the metrics endpoint) instead of re-scanning the
folder on every run, reports the bytes it freed back to that cache (so the next run does not
delete the same over-the-limit amount again), and a short `fixedDelay` between runs (never
overlapping) bounds how far the backlog can grow. Every run logs the deleted traces/sec and freed
bytes/sec rates.

Clean-up failures are logged as warnings and never stop the application. A failure to delete the
log file(s) of one trace does not affect the other traces of the run; files of traces that are
already gone from the database are removed by an orphan sweep (aged files whose trace ids have no
rows left, bounded per run), so the size cap stays enforceable.

The clean-up task and the 5-minute folder size re-calculation share Spring's scheduler:
`spring.task.scheduling.pool.size` (the shipped `application.properties` sets `2`) keeps the size
recalculation from serializing with a running clean-up pass.

### Ingestion server configuration

The Netty server that accepts log events reads a JSON config file pointed to by
`netty.server.config.file-location` (default `netty-config.json`, resolved relative to the
application working directory). The file is read once at startup; a missing file falls back to
listening on port `4223` with no restrictions and no users, while a malformed file fails startup:

```json
{
  "serverBindingConfig": {
    "port": 4223
  },
  "restrictedToIps": [],
  "users": [
    {
      "name": "client",
      "password": "123",
      "restrictedToIps": []
    }
  ]
}
```

| Field | Meaning |
|---|---|
| `serverBindingConfig.port` | TCP port the ingestion server listens on |
| `restrictedToIps` | Global client IP whitelist; empty/missing means connections from any IP are accepted (with a warning) |
| `users[].name`, `users[].password` | Credentials a client authenticates with |
| `users[].restrictedToIps` | Optional per-user IP whitelist; empty means any IP |

Both the local stack and the published Docker Hub image ship this file baked in at
`/home/java/netty-config.json` inside the container: the local stack builds it from
`run-dlog-locally/inputs/netty-config.json` (see **Running DLog locally with Docker**), and
deployments from the published image override it at run time as described in
**Deploying from the Docker Hub image** - the baked-in default carries the demo ingestion
user `client` / `123` and should be replaced before exposing the ingestion port.

### Limits

DLog imposes few hard limits; these are the ones it has.

Trace model:

* Trace and span ids are strings of up to 10 characters (DB columns are `varchar(10)`). The client
  generates 8-character trace ids by default from an alphanumeric alphabet plus `_` (the
  look-alike `O` and `l` are excluded).
* Each trace has one root span whose id equals the trace id and which has no parent span; child
  spans reference their parent span id and form a tree. The number and nesting depth of child
  spans per trace is not limited by DLog.
* Events per trace are not limited either: they are appended to the trace's log file. The practical
  bounds are disk space and the retention settings above.
* One event travels as a single zlib-compressed, length-prefixed frame: at most 64 KiB compressed
  and at most 640 KiB after decompression (10x cap). Larger events are rejected by the server's
  frame decoder and are not stored (a warning is logged).

Stored fields are truncated to the database column widths before insert (the log message itself is
never truncated - it lives in the trace's file):

| Field | Kept characters |
|---|---|
| service name | 38 |
| service version | 29 |
| node IP | 38 |
| node name | 38 |
| action | 127 |
| user | 49 |
| IP | 38 |

Server ingestion and persistence:

* At most 10 000 events are in flight between the network and persistence. Beyond that the server
  pauses reading on the connection - TCP backpressure propagates to the client - and resumes once
  at least 1 000 permits are free again. The server never discards events; slow clients are slowed
  down instead.
* `logs-persist.shards` (default `4`) - number of persist workers/locks, also used to shard the
  trace file streams by trace id.
* `logs-persist.max-batch` (default `100`) - maximum number of events one shard worker persists in
  a single batch.
* Newly persisted events become visible to queries within about 2 seconds: span index updates and
  file flushes are deferred to amortize writes.

Client-side tunables (public fields of the `DLogAppender` (Log4j2) or `DLogAppenderLogback` (Logback)
appenders - both share the same async dispatch core and are wired as described in
**Client Java Spring Applications**):

* `tooManyPendingMessagesThreshold` (`20000`) - when more events than this are pending dispatch,
  the oldest queued events are discarded. The appender never blocks the application thread.
* `sendBatchSize` (`256`) - events grouped into one sender submission.
* Sender retry pacing: `100` ms while the sender is temporarily not ready, `5` s after a failed
  submission.
* Netty sender bounds: at most `1024` outstanding writes with `32`/`128` KiB write-buffer
  watermarks, `5` s connect timeout, `10` s authentication response timeout, `10` s per-write
  timeout, heartbeat ping every `5` s with the channel considered unhealthy after `15` s without a
  pong, and reconnect backoff starting at `250` ms doubling up to `30` s.

**NOTE**: The `--max-events` and `--max-message-bytes` parameters of the resilience tool (see
**Resilience testing**) bound the generated test data only - they are not server-enforced limits.

## Heads-up warning on WebUI usage

When performing text search within logs, make sure to add as many filters as possible (service, action, user, etc..)
because there is no full-text index, search is done via reading all logs and performing sub-string search so it is
better to narrow scope as much as possible before running such search.

# Client Java Spring Applications

That is the application (s) that will send logs to DLog.

## One-time configuration

### Step 1: Add Maven dependency:

```xml

<dependencies>
    <dependency>
        <groupId>com.github.skarpushin</groupId>
        <artifactId>dlog-client</artifactId>
        <version>1.1.0</version>
    </dependency>
</dependencies>
```

or, for Gradle:

```groovy

implementation 'com.github.skarpushin:dlog-client:1.0.0'
```

**NOTE**: You can check-out latest published version here: https://central.sonatype.com/artifact/com.github.skarpushin/dlog-client

### Step 1.1: Alternative: import the `dlog-bom` into `dependencyManagement`

Instead of pinning the version of every DLog artifact you depend on, you can import `dlog-bom` into the
`dependencyManagement` section - it aligns all DLog artifacts (`dlog-client`, `dlog-shared`) to a single
version:

```xml

<dependencyManagement>
    <dependencies>
        <dependency>
            <groupId>com.github.skarpushin</groupId>
            <artifactId>dlog-bom</artifactId>
            <version>1.1.0</version>
            <type>pom</type>
            <scope>import</scope>
        </dependency>
    </dependencies>
</dependencyManagement>
```

and then declare dependencies without versions:

```xml

<dependencies>
    <dependency>
        <groupId>com.github.skarpushin</groupId>
        <artifactId>dlog-client</artifactId>
    </dependency>
</dependencies>
```

or, for Gradle (requires the `io.spring.dependency-management` plugin):

```groovy

dependencyManagement {
    imports {
        mavenBom 'com.github.skarpushin:dlog-bom:1.0.0'
    }
}

dependencies {
    implementation 'com.github.skarpushin:dlog-client'
}
```

**NOTE**: The BOM manages only the DLog artifacts themselves. Versions of third-party libraries used by
`dlog-client` (like netty) still come from whatever manages your dependencies - see the section below if
you use `spring-boot-dependencies`.

### Step 1.2: When using `spring-boot-dependencies` in dependencyManagement

When using `spring-boot-dependencies` in dependencyManagement you might bump into jar hell
problem where pulled dependency versions are significantly older than needed. In that case you need to manually
add those dependencies to `dependencyManagement` section like this - see below.

Required versions:

* netty.version = `4.1.108.Final` (could be a bit lower, but not significantly)

```xml

<dependencyManagement>
    <dependencies>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-dependencies</artifactId>
            <version>2.0.4.RELEASE</version>
            <type>pom</type>
            <scope>import</scope>
        </dependency>

        <dependency>
            <groupId>io.netty</groupId>
            <artifactId>netty-buffer</artifactId>
            <version>${netty.version}</version>
        </dependency>
        <dependency>
            <groupId>io.netty</groupId>
            <artifactId>netty-codec</artifactId>
            <version>${netty.version}</version>
        </dependency>
        <dependency>
            <groupId>io.netty</groupId>
            <artifactId>netty-common</artifactId>
            <version>${netty.version}</version>
        </dependency>
        <dependency>
            <groupId>io.netty</groupId>
            <artifactId>netty-handler</artifactId>
            <version>${netty.version}</version>
        </dependency>
        <dependency>
            <groupId>io.netty</groupId>
            <artifactId>netty-resolver</artifactId>
            <version>${netty.version}</version>
        </dependency>
        <dependency>
            <groupId>io.netty</groupId>
            <artifactId>netty-transport</artifactId>
            <version>${netty.version}</version>
        </dependency>
        <dependency>
            <groupId>io.netty</groupId>
            <artifactId>netty-transport-native-unix-common</artifactId>
            <version>${netty.version}</version>
        </dependency>
        <dependency>
            <groupId>io.netty</groupId>
            <artifactId>netty-transport-native-epoll</artifactId>
            <version>${netty.version}</version>
        </dependency>
        <dependency>
            <groupId>io.netty</groupId>
            <artifactId>netty-transport-native-kqueue</artifactId>
            <version>${netty.version}</version>
        </dependency>
        <dependency>
            <groupId>io.netty</groupId>
            <artifactId>netty-transport-rxtx</artifactId>
            <version>${netty.version}</version>
        </dependency>
        <dependency>
            <groupId>io.netty</groupId>
            <artifactId>netty-transport-sctp</artifactId>
            <version>${netty.version}</version>
        </dependency>
        <dependency>
            <groupId>io.netty</groupId>
            <artifactId>netty-transport-udt</artifactId>
            <version>${netty.version}</version>
        </dependency>
    </dependencies>
</dependencyManagement>
```

### Step 2: Add servlet filter to one of your Spring Configuration classes

This filter will automatically initialize either new Trace or Nested Span based on HTTP request headers and populate
basic
insights like Action (HTTP method and URL) and IP address.

```java

@Bean
public FilterRegistrationBean<DLogServletFilter> dLogServletFilter() {
    return DLogConfigServletMethods.servletFilter();
}
```

### Step 3: Add LogEventSender and configure DLogAppender

**NOTE**: You might want to disable this configuration for local developers environment by default. I.e. you can add
profile `dlog` and use this to conditionally initialize beans

**NOTE 2**: Make sure to customize `MicroserviceExecutionInfo` bean initialization so it would provide actual
information. Below is an opinionated version based on `git-commit-id-plugin` maven git build plugin.

```java

@Configuration
public class DLogConfig {
    @Bean
    @Profile("dlog")
    MicroserviceExecutionInfo microserviceExecutionInfo(
            @Value("${git.branch}") String branch,
            @Value("${git.commit.id.abbrev}") String commit) {
        return new MicroserviceExecutionInfoStaticImpl(
                "TODO: Put your service name here",
                branch + "-" + commit,
                null, // optional
                // \/ this works on Linux. For windows do System.getenv("COMPUTERNAME")
                System.getenv("HOSTNAME")
        );
    }

    @Bean
    @Profile("dlog")
    LogEventSender logEventSender(
            @Value("${dlog.server.host}") String host,
            @Value("${dlog.server.port}") int port,
            @Value("${dlog.server.user}") String user,
            @Value("${dlog.server.password}") String password,
            MicroserviceExecutionInfo microserviceExecutionInfo) {

        return DLogConfigNettyMethods.buildNettySender(
                host, port, user, password, microserviceExecutionInfo);
    }

    /** This bean allows you to keep an eye on pending messages queue size */
    @Bean
    @Profile("dlog")
    DLogAppenderHealthIndicator dLogAppenderHealthIndicator() {
        return new DLogAppenderHealthIndicator();
    }

    @Bean
    @Profile("!dlog")
    String disableDLog() {
        // NOTE: DLog must be explicitly disabled if it is not needed 
        DLogAppender.INSTANCE.disable();
        return "ok";
    }

    @Bean
    @Profile("dlog")
    DLogCloserOnApplicationStartFailure closeDLogOnAppStartFailure() {
        return new DLogCloserOnApplicationStartFailure();
    }
}
```

### Step 3.1. Adjust the way how version information is resolved

In the example above we use git information. In order for this information to be resolved, you can use maven build
plugin like this:

```xml

<plugin>
    <groupId>pl.project13.maven</groupId>
    <artifactId>git-commit-id-plugin</artifactId>
    <version>4.9.10</version>
    <executions>
        <execution>
            <id>get-the-git-infos</id>
            <goals>
                <goal>revision</goal>
            </goals>
            <phase>initialize</phase>
        </execution>
    </executions>
    <configuration>
        <generateGitPropertiesFile>true</generateGitPropertiesFile>
        <generateGitPropertiesFilename>
            ${project.build.outputDirectory}/git.properties
        </generateGitPropertiesFilename>
        <includeOnlyProperties>
            <includeOnlyProperty>^git.build.(time|version)$</includeOnlyProperty>
            <includeOnlyProperty>^git.commit.id.(abbrev|full)$</includeOnlyProperty>
            <includeOnlyProperty>^git.branch$</includeOnlyProperty>
        </includeOnlyProperties>
        <commitIdGenerationMode>full</commitIdGenerationMode>
    </configuration>
</plugin>
```

And then you need to make sure `git.properties` file will be loaded. Add this annotation to
your configuration file:

```java

@Configuration
@PropertySource(value = "classpath:/git.properties")
public class YourConfig {
    // ...
}
```

**NOTE**: If your build fails locally, just run `mvn git-commit-id:revision` -- that will generate missing
`git.properties` file.

### Step 4: Spring Security: Augment configuration to include User into Log insights:

Register `DLogUserToLogContextFilter` bean:

```java

@Bean
public DLogUserToLogContextFilter dLogUserToLogContextFilter() {
    return new DLogUserToLogContextFilter();
}

// This is needed to avoid registering this bean in servlet filter chain too
@Bean
public FilterRegistrationBean<DLogUserToLogContextFilter> dLogUserToLogContextFilterRegistration(
        DLogUserToLogContextFilter filter) {
    FilterRegistrationBean<DLogUserToLogContextFilter> ret = new FilterRegistrationBean<>();
    ret.setFilter(filter);
    ret.setEnabled(false);
    return ret;
}
```

Augment `HttpSecurity` configuration like this:

```java
addFilterAfter(dLogUserToLogContextFilter, SessionManagementFilter .class);
```

**IMPORTANT**: `dLogUserToLogContextFilter` must be **AFTER** SecurityContext is initialized.
So if you do some JWT authorization, put this filter after JWT authorization filter of your choice

### Step 5: Augment Log4J2 logger configuration:

Add `packages` attribute to `Configuration` element:

```xml

<Configuration packages="org.dlog.client.appender.log4j2">
```

Define appender:

```xml

<Appenders>
    <DLogAppender name="dlog"/>
</Appenders>
```

Use this appender as any other appender:

```xml

<Root level="info">
    <!-- NOTE: We write only errors to Console as a default setting on Prod env -->
    <AppenderRef ref="Console" level="error"/>
    <AppenderRef ref="dlog"/>
</Root>
```

**NOTE**: For local development you might want to introduce alternative logging configuration
which will be more verbose when writing to console

### Step 5 (alternative): If your application uses Logback (Spring Boot's default)

Spring Boot applications log through Logback by default. In that case skip the Log4j2 configuration above
and declare the DLog appender in `logback.xml` instead:

```xml

<configuration>
    <appender name="CONSOLE" class="ch.qos.logback.core.ConsoleAppender">
        <encoder>
            <pattern>%d{HH:mm:ss.SSS} [%thread] %-5level %logger{36} - %msg%n</pattern>
        </encoder>
    </appender>

    <appender name="dlog" class="org.dlog.client.appender.logback.DLogAppenderLogback"/>

    <root level="info">
        <appender-ref ref="CONSOLE"/>
        <appender-ref ref="dlog"/>
    </root>
</configuration>
```

The appender is instantiated by Logback during configuration initialization (earlier than Spring beans are
created), so it starts buffering events immediately and delivers them once the sender is wired. Inject the
dependencies with the Logback-specific helper (everything else - servlet filter, `MicroserviceExecutionInfo`,
trace propagation - stays exactly the same):

```java

@Bean
@Profile("dlog")
LogEventSender logEventSender(
        @Value("${dlog.server.host}") String host,
        @Value("${dlog.server.port}") int port,
        @Value("${dlog.server.user}") String user,
        @Value("${dlog.server.password}") String password,
        MicroserviceExecutionInfo microserviceExecutionInfo) {

    return DLogConfigLogbackMethods.buildNettySender(
            host, port, user, password, microserviceExecutionInfo);
}

/** This bean allows you to keep an eye on pending messages queue size */
@Bean
@Profile("dlog")
DLogAppenderHealthIndicator dLogAppenderHealthIndicator() {
    return new DLogAppenderHealthIndicator(DLogAppenderLogback.INSTANCE);
}

@Bean
@Profile("!dlog")
String disableDLog() {
    // NOTE: DLog must be explicitly disabled if it is not needed
    DLogAppenderLogback.INSTANCE.disable();
    return "ok";
}
```

**NOTE**: `DLogAppenderHealthIndicator` accepts either backend: call it without arguments for the Log4j2
`DLogAppender.INSTANCE`, or pass any appender implementing `LogEventBufferMetrics` (both appenders do).

## How to Define custom Span

During usual handling of requests you won't need to do this manually. But in cases when you spawn new threads or do some
other kinds of async-processing, you'll need to create new spans manually.

```java
try(LogSpan ignored = DLogContextHolder.newSpan("custom action name")){
        // ... your code goes here
        // try-with-resources needed so that span will be automatically closed and thread locals cleaned 
        }
// !!! WARNING !!! Span will be closed as soon as execution leaves `try` block, `catch` is NOT covered by the same span
```

## Auto-creation of LogSpan for @Scheduled methods

If your application uses `@EnableScheduling`, make sure to wrap executions to automatically create LogSpans.
You need to define `ScheduledExecutorService` bean like this:

```java

@Configuration
@EnableScheduling
public class SchedulerConfig {
    @Bean
    ScheduledExecutorService scheduledExecutorService() {
        return new ScheduledExecutorServiceWrapper(
                Executors.newScheduledThreadPool(16 /*tbd: adjust as needed*/),
                new WrapperFactoryDLogImpl());
    }
}
```

**NOTE**: By default generated action names will be pretty long and sometimes not descriptive enough. So it is
recommended to adjust action name in the first line of your scheduled method like this:

```java

@Scheduled(fixedDelay = 2000)
public void yourScheduledMethod() {
    DLogContextHolder.get().setAction("Your background task name");
    // ...
}
```

## Propagate Trace ID when calling other microservices via HTTP

### Option 1: _Automagically_ when using RestTemplate

Just add an interceptor (first in a chain) like this:

```java

@Bean
public RestTemplate restTemplate() {
    // ... your code to init yourRequestFactory

    List<ClientHttpRequestInterceptor> interceptors = new ArrayList<>();
    interceptors.add(new DLogTraceIdPropagatingInterceptor());
    InterceptingClientHttpRequestFactory interceptingRequestFactory =
            new InterceptingClientHttpRequestFactory(yourRequestFactory, interceptors);

    return new RestTemplate(interceptingRequestFactory);
}
```

### Option 2: Manually when using some other HTTP client

Make sure to include following 2 headers:

* `X-DLog-TraceID` put current TraceID that can be resolved by calling `DLogContextHolder.get().getTraceId()`
* `X-DLog-ParentSpanID` put current SpanID there (do NOT confuse with current ParentSpanID) that can be resolved by
  calling `DLogContextHolder.get().getSpanId()`

**NOTE**: Of course LogSpan supposed to be initialized by this point, otherwise you'll get an exception when calling
`DLogContextHolder.get()`  

# End-to-end tests

The `dlog-e2e` Maven module exercises the DLog client, server, persistence, authentication, and browser UI.
It starts disposable MariaDB, PostgreSQL, Keycloak, and Chrome containers; no external service
configuration or preinstalled browser is needed.

Run the suite from the repository root with Java 17+, Maven, and a running Docker environment:

```text
mvn -pl dlog-e2e -am test
```

The MariaDB scenario authenticates with the DLog database user tables. The PostgreSQL scenario logs
in through the disposable OIDC realm in Keycloak.

The `dlog-e2e-logback` module proves the Logback client appender (`DLogAppenderLogback`, used by
applications whose slf4j backend is Logback, Spring Boot's default). It binds slf4j to Logback only
(the `dlog-e2e` classpath must stay Log4j2-only), logs through a real `LoggerContext` over the Netty
pipeline to a real server, and verifies that message, level, MDC context and the exception chain
land in the database and the line storage files. It starts a disposable MariaDB container only:

```text
mvn -pl dlog-e2e-logback -am test
```

# Resilience testing

The `dlog-resilience` module is a command-line executable JAR used for DLog resilience testing. It has three run modes:

* `generate` (default) - generates random log traces, submits them to a DLog server through the real
  end-to-end logging pipeline (slf4j → log4j2 → `DLogAppender` → Netty sender), and records reference
  data to an external file. The reference data describes exactly what was sent to the slf4j API.
* `verify` - reads the reference file written by `generate`, logs into the DLog Web UI, fetches every
  referenced trace through the Web UI's JSON API, recomputes the reference metrics from the returned
  messages and compares them with the reference data, proving that everything sent to slf4j reached
  the server.
* `throughput` - paced variant of `generate` that continuously adapts its event production rate to
  measure the maximum end-to-end throughput the pipeline absorbs without discarding events.

## How submission works

The tool logs exactly like a real application:

1. Each worker thread generates a trace inside its own root span, so trace ids are generated by
   the DLog client and events carry the span context via the log4j2 thread context. At startup the
   generator builds a pool of 100 generic HTTP actions (like `POST /users`, `GET /me/info`) and a
   pool of 50 users; every trace randomly picks one of each and applies them via the span's action
   name and `span.setUser(...)`, so all events of the trace carry that action and user.
2. Events are logged via slf4j (`info`/`warn`/`debug`, terminal exceptions via
   `error(message, throwable)` with real chained `Throwable`s).
3. log4j2 (packaged `log4j2.xml`, plugin discovered via the `packages` attribute) delivers events to
   `DLogAppender`, which buffers them and dispatches asynchronously over a single
   `DLogConnection` (one Netty connection with its own retry and reconnection behavior).

The reference file describes exactly what the tool sent to the slf4j API - the reference metrics are
computed at the logging call sites, not on the delivery side. The purpose of the resilience test is
to make sure that everything sent to slf4j reached the server: any difference found by verification
means data loss in the delivery pipeline. By default the generator paces events: every event is
preceded by a uniformly random pause of 0..`--event-delay-millis` milliseconds (default 4, ~2 ms on
average), so workers log at a realistic pace instead of a flood. With `--event-delay-millis 0`
workers log at full speed with no throttling, exactly like a real application that only calls
slf4j. Everything the pipeline does under that load is production behavior and is what the test
observes: the appender's bounded queue (including its discard-oldest behavior once its pending
threshold is exceeded), the sender's retries and reconnections. If the generator outruns the
pipeline and the appender discards events, that is visible in the summary counters - and the
`verify` mode reports it as missing data, which is a true statement about the pipeline under that
load. Timestamps are the real clock, so events of one trace may share the same millisecond; verify
compares trace content, not event ordering.

The generator performs no validation or verification of the communication between the client and
the server - a real application would not do that either. It only sends data and records reference
data; the dispatch and delivery counters in the `summary` record (dispatched/discarded events,
accepted writes, asynchronous write failures) are informational diagnostics that never affect the
run or its exit code. Judging whether everything reached the server is entirely the separate
`verify` mode's job.

## Usage

```bash
mvn -pl dlog-resilience -am package
java -jar dlog-resilience/target/dlog-resilience.jar --help
java -jar dlog-resilience/target/dlog-resilience.jar [generate|verify|throughput] [--key value ...]
```

Parameters can be passed as `--key value` or `--key=value`. Defaults are shown in parentheses.
Each mode has its own parameter set.

### Parameters for "generate" mode

| Parameter                    | Default                             | Description                                                             |
|------------------------------|-------------------------------------|-------------------------------------------------------------------------|
| `--host`                     | `localhost`                         | DLog server host                                                        |
| `--port`                     | `4223`                              | DLog Netty inbound server port                                          |
| `--user`                     | `client`                            | User for authentication                                                 |
| `--password`                 | `123`                               | Password for authentication                                             |
| `--threads`                  | `4`                                 | Trace generation worker threads (all share one appender connection)     |
| `--duration-hours`           | `1`                                 | Run duration limit in hours; `<= 0` means unbounded                     |
| `--traces`                   | `0`                                 | Total traces to generate; `0` means unbounded                           |
| `--max-events`               | `20000`                             | Maximum number of events per trace (actual count is random, 1..max)     |
| `--max-message-bytes`        | `16384`                             | Maximum single message size in bytes (actual size is random)            |
| `--exception-rate`           | `0.3`                               | Probability that a trace ends with an ERROR record with exception chain |
| `--event-delay-millis`       | `4`                                 | Maximum random pause between events in ms; `0` means full speed         |
| `--connect-timeout-seconds`  | `30`                                | Authentication wait budget (see elaborate explanation below)            |
| `--output`                   | `./dlog-resilience-reference.jsonl` | Reference output file (JSONL)                                           |
| `--seed`                     | random                              | Random seed for reproducible runs                                       |

Exit codes: `0` - success, `1` - run failure (could not authenticate within the startup budget,
reference-file I/O, generation errors), `2` - usage error or unsupported mode. The run never fails
because of discarded events or undelivered writes - the generator does not validate the
client-server communication.

### Authentication wait budget (`--connect-timeout-seconds`)

The value is a startup-only budget: it bounds how long the tool waits for an *authenticated*
connection before failing the run with exit code 1 (the reference file then contains the `run`
header with zero traces and no `summary` record). "Ready" means the Netty channel is connected and
the server has confirmed the credentials - a plain TCP connect is not enough. Its purpose is to
fail fast instead of hanging forever: without this bound, pointing the tool at a wrong
`--host`/`--port`, wrong credentials, or a server that is simply not started yet would make it wait
(and retry) indefinitely. A typical use case is starting the generator before the DLog server - if
the server needs longer than 30s to boot, raise the value (e.g. `--connect-timeout-seconds 120`)
instead of restarting the tool. The parameter has no effect after startup: once authentication
succeeded, the run duration is governed by `--duration-hours`/`--traces`, and disconnects or
reconnects during the run are handled by the sender's own production retry behavior.

Example - 2 threads, exactly 50 traces, small traces:

```bash
java -jar dlog-resilience/target/dlog-resilience.jar generate --threads 2 --traces 50 --max-events 100
```

Interrupting the run (CTRL-C/SIGINT) requests a graceful stop: workers finish the trace they are
currently generating and exit; completed traces remain in the reference file. Random event pauses
are skipped once the stop is requested, so the in-flight trace finishes at full speed within the
grace period. Events already accepted by the appender are drained (bounded by 60s) before the
connection closes. If the JVM is halted before draining completes, events buffered by the appender
may be lost - this matches the appender's best-effort shutdown semantics.

### Parameters for "verify" mode

| Parameter                    | Default                             | Description                                                             |
|------------------------------|-------------------------------------|-------------------------------------------------------------------------|
| `--url`                      | `http://localhost:8080`             | DLog Web UI base URL                                                    |
| `--user`                     | `admin`                             | Web UI user for authentication                                          |
| `--password`                 | `pwd1`                              | Web UI password for authentication                                      |
| `--input`                    | `./dlog-resilience-reference.jsonl` | Reference input file (JSONL)                                            |
| `--threads`                  | `4`                                 | Parallel trace fetch workers (all share one Web UI session)             |
| `--connect-timeout-seconds`  | `30`                                | HTTP connect timeout; fail fast when the Web UI is not reachable        |

Exit codes: `0` - every reference trace was checked and matches the server data, `1` - verification
failure (missing traces, mismatched event counts / messages lengths / messages hashes, fetch
errors, reference-file I/O, failed login), `2` - usage error or unsupported mode. Skipped malformed
reference file lines are reported as a warning and do not fail the run.

Example - verify a reference file against a locally running stack:

```bash
java -jar dlog-resilience/target/dlog-resilience.jar verify --url http://localhost:8080 --user admin --password pwd1
```

### Parameters for "throughput" mode

Accepts all `generate` parameters except `--event-delay-millis` (with the differing defaults
shown below) plus:

| Parameter                   | Default                             | Description                                                          |
|-----------------------------|-------------------------------------|----------------------------------------------------------------------|
| `--max-events`              | `200`                               | Maximum number of events per trace (overrides the generate default)  |
| `--start-rate-eps`          | `1000`                              | Initial shared event production rate in events per second            |
| `--min-rate-eps`            | `50`                                | Lower bound for the auto-tuned rate                                  |
| `--adjust-interval-seconds` | `2`                                 | How often the governor samples counters and adjusts the rate         |
| `--output`                  | `./dlog-throughput-reference.jsonl` | Reference output file (JSONL)                                        |

Exit codes: `0` - success, `1` - run failure (same meanings as for `generate`), `2` - usage error or
unsupported mode. As in `generate`, the run never fails because of discarded events.

For a ready-to-run example command, reference numbers, and how to compare rates between runs, see
**Throughput notes** below.

All workers share one rate limiter (one permit per generated event), and a governor thread samples
the appender and sender counters every `--adjust-interval-seconds`: a window with discarded events,
a pending queue above half the appender threshold, an in-flight write backlog at the sender filling
at least half of its bound, or new asynchronous write failures backs the rate off (halving it,
floored at `--min-rate-eps`), while a clean window probes upward by multiplying the rate by 1.25.

The run stops itself once the rate ceiling is found:

* probing reproduces the same saturation peak - the peak sustained dispatch rate of the new
  saturation cycle did not improve on the previous cycle's peak by more than 5% (measurement
  jitter), so further probing would only oscillate;
* even the minimum rate saturates - the rate stays pinned at `--min-rate-eps` for three consecutive
  saturated windows.

When a ceiling is declared the governor requests a graceful stop (workers finish their current
traces), the summary prints `stopped at rate ceiling: yes` together with the peak sustained
dispatch rate observed in discard-free windows - the measured maximum end-to-end throughput - and
the process exits with code 0. `--duration-hours` remains only as a safety bound for stacks that
never saturate. The appender never provokes the sender's rejection path: when the sender's in-flight
budget is exhausted it drains only the events that still fit and keeps the rest pending until
write completions free capacity, so no "Cannot send, too many writes are outstanding" failure
messages appear while probing past the ceiling. The final discarded-events counter may still be
non-zero from the saturated windows.

## Verify mode

Verification connects to the DLog Web UI (not the Netty inbound server): it performs the same
form-based login as the browser (GET `/login` for the CSRF token, POST `/login` with the
credentials) and then fetches every trace listed in the reference file through the JSON API
`GET /api/trace/{traceId}/logs`, which streams the trace's events as newline-delimited JSON - one
JSON object per line, exactly like the storage format. Events are parsed line by line, so traces
of any size are verified with flat memory use.

For every fetched trace the tool recomputes the same metrics as during generation (via the same
`TraceMetrics` code) and compares them with the reference record. Mismatch categories are counted
independently:

* **traces checked** - reference traces found on the server and fully compared;
* **missing traces** - reference traces the server knows nothing about (reported as an absolute
  number and as a percentage of the total number of reference traces);
* **traces with mismatched events count** - the server returned fewer/more events than were sent;
* **traces with mismatched messages length** - the total size of the returned messages differs;
* **traces with mismatched messages hash** - the SHA-256 over all returned messages differs,
  which catches reordered, altered or merged events even when sizes and counts happen to match.

A trace with a dropped event shows up in the events-count, messages-length and messages-hash
counters at once. Up to ten sample trace ids per non-empty category are printed with the summary;
a category is a data-loss signal, so any non-zero counter (or a fetch error) fails the run with
exit code 1. A trace is considered missing when the server answers 404 for its id - the Web UI
API reports unknown trace ids (and traces without stored events) that way.

## Generated data

Every event gets a random message made of ASCII words (size 1..`--max-message-bytes`). Each trace
gets a random number of events (1..`--max-events`), so its total size is bounded by
`max-events * max-message-bytes`. With probability `--exception-rate` the last record of a trace is
an ERROR record carrying a real exception chain (1..3 chained `Throwable`s of runtime exception
types with JVM-captured stack traces), which mirrors the typical shape of a real trace. Trace ids
are generated by the DLog client (8 alphanumeric characters). Every trace carries a realistic
context: a random HTTP action (picked from the pool of 100 generated at startup) as its action
name and a random user (picked from the pool of 50). Both pools are derived from the seed, so
runs with the same `--seed` reproduce them together with the generated messages.

## Reference file format

JSONL - one JSON object per line. Together the records are an inventory of exactly what the tool
sent to the slf4j API; the `verify` mode compares it with what the server actually stored:

1. `run` header: run id, start time, resolved seed, and generation parameters.
2. one `trace` record per fully generated trace:
   * `traceId` - client-generated id of the trace
   * `eventCount` - number of events sent to slf4j
   * `lineCount` - number of text lines the trace occupies when rendered (message lines plus, for
     each chained exception, its headline and stack trace rows)
   * `totalMessagesLength` - total length of all messages in bytes (UTF-8, messages only)
   * `messagesHash` - SHA-256 over all messages in the order they were sent to slf4j, where each
     message's UTF-8 bytes are followed by a `\n` separator
3. `summary` record: traces completed, elapsed time, dispatched/discarded events (appender
   counters), accepted writes and asynchronous write failures (sender counters). These counters are
   informational diagnostics only - the generator records them but never evaluates them, and the
   run never fails because of their values.

The file is written incrementally, so an interrupted run still leaves valid reference data for all
completed traces. To reproduce the same generated messages/sizes/exception choices, pass the seed
from the `run` header via `--seed` (trace ids themselves are always freshly generated by the DLog
client).

# Throughput notes

The numbers below are rough reference points, not promises or benchmarks. They were measured with
the `throughput` run mode of `dlog-resilience` (see **Resilience testing** above).

Hardware used for these measurements (November 2026): one developer machine doing everything at
once - AMD Ryzen 9 7950X3D CPU, WSL2 VM with 8 cores / 16 threads and ~30 GiB RAM, local
ext4 SSD-backed disk. DLog Web App and PostgreSQL were running in Docker Compose containers on
that same machine, and the load generator ran next to them, so all traffic went over loopback with
practically zero network latency.

Measured end-to-end delivery rates (events per second, ~10 minute runs, 8 producer threads,
messages up to 256 bytes, 30% of traces ending with an exception):

* ~38,000 events/sec sustained on average, ~89,000 events/sec peak discard-free - batched client
  plus trace-id-sharded, batched server persistence; zero asynchronous write failures across the
  whole run

Exact command that produced the numbers above, against the local stack deployed by
`run-dlog-locally/rebuild-and-redeploy.sh` (load generator on the same machine, so all traffic
went over loopback):

```bash
cd run-dlog-locally
./run-client.sh throughput --threads 8 --duration-hours 0.17 --max-message-bytes 256 --start-rate-eps 5000
```

Equivalent raw invocation without the helper script:

```bash
java -jar dlog-resilience/target/dlog-resilience.jar throughput --host localhost --port 4223 \
  --user client --password 123 --threads 8 --duration-hours 0.17 --max-message-bytes 256 \
  --start-rate-eps 5000
```

Everything else (`--max-events 200`, `--exception-rate 0.3`) is the `throughput` mode's defaults.
`--duration-hours 0.17` (~10 minutes) was only a safety bound for that run: the current `throughput`
mode stops itself once it finds the rate ceiling, typically much sooner, so short self-stopped runs
report a lower overall average (ramp-up included, less JIT warm-up) - compare the "peak sustained
dispatch rate" printed by the summary, not the overall average, and only between runs of equal
`--max-message-bytes`.

**NOTE**: events/sec numbers are only comparable between runs with the same `--max-message-bytes`.
The pipeline saturates on bytes per second, not events per second: the same hardware with the
default parameters (`--max-message-bytes 16384`, ~8 KiB average messages, 4 threads) saturates
around ~4,800 events/sec (~39 MB/s of payload), while the 256-byte workload above moves only
~5 MB/s at ~38,000 events/sec. Always quote `--max-message-bytes` together with an events/sec
figure - the resolved parameters of every run are recorded in the first line (`"recordType":"run"`)
of its reference file.

**IMPORTANT**: do not extrapolate these numbers to your environment. They describe exactly one
hardware and network setup. Always re-measure throughput on the actual target machines that are
about to be used before drawing any capacity planning conclusions - real deployments are often
slower because of network latency between your services and the DLog server, network-attached
disks, shared or throttled virtual CPUs, and noisy neighbors. Cloud VPC instances in particular
can be noticeably slower than a local developer workstation, and the loopback-heavy measurement
above is a best-case setup.
