# DLog Server (Backend and WebUI)

DLog server is the `dlog-webapp` module: the backend that stores reported logs and provides the
Web UI for navigating and reading them. This document first explains the backend configuration
(login profiles, database, logs storage and retention, ingestion server configuration, limits),
then how to run the server using the Docker Hub image or by building the image locally from
sources with the `run-dlog-locally` scripts.

## Installation and configuration

### Login profile

DLog Web App keeps authorization independent from the authentication provider. The whole WebUI
is accessible to users granted either `ROLE_ADMIN` or `ROLE_DLOG`. Prefer the dedicated
`ROLE_DLOG` when the authentication provider allows granular permissions configuration and the
wide admin role would be inappropriate. Activate exactly one of the following Spring profiles
when running the application:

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

#### Using Amazon Cognito (AWS) as the OIDC provider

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

#### Using AWS IAM Identity Center as the identity source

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

### Database profile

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

### Logs storage, clean-up and retention

Log message text is stored as one gzip-compressed JSONL file per trace under
`logdata.storage.base-path` (default `log-data`); the database keeps the span rows and exception
tables that the Web UI queries.

A scheduled task runs every `maintenance.cleanup.interval-seconds` seconds (code default `60`,
shipped `application.properties` sets the same value) and applies two clean-up passes:

* **Size pass** - while the stored log files sum up to more than `maintenance.max-logs-size`, the
  oldest traces are deleted until they are back under the limit. File sizes are summed as the
  filesystem reports them; blocks allocated around small files are not counted, so a folder of many
  small files can occupy more disk than this limit. The value is a human-readable size: a plain
  byte count or `<n> KB`/`MB`/`GB` with a space before the unit (1024-based), e.g.
  `50 GB`, not `50GB`. The property is required (no code default); the shipped
  `application.properties` sets `10 GB`.
* **Age pass** - traces whose root span finished more than `maintenance.cleanup.maxage-days` days
  ago are deleted. The code default is 45 days; the startup check rejects values of one day or
  less, so the smallest usable value is 2.

Both passes delete whole traces: all span rows of the trace, its exception instance rows and its
stored log file(s). They are built to keep up with ingestion: traces are deleted in batched pages
of 500 with a single `DELETE` query per table per page, the size pass starts from the cached
folder size (seeded once at startup and updated as files close or are deleted, see the metrics
endpoint) instead of re-scanning the folder on every run, reports the bytes it freed back to that
cache (so the next run does not delete the same over-the-limit amount again), and a short
`fixedDelay` between runs (never
overlapping) bounds how far the backlog can grow. Every run logs the deleted traces/sec and freed
bytes/sec rates.

Clean-up failures are logged as warnings and never stop the application. A failure to delete the
log file(s) of one trace does not affect the other traces of the run; files of traces that are
already gone from the database are removed by an orphan sweep (aged files whose trace ids have no
rows left, bounded per run), so the size cap stays enforceable.

The clean-up task and startup folder-size seed share Spring's scheduler:
`spring.task.scheduling.pool.size` (the shipped `application.properties` sets `2`) keeps the seed
from serializing with a running clean-up pass.

When running the published Docker image (or any other container deployment), these properties are
adjusted through environment variables - see
[Adjusting log clean-up and retention](#adjusting-log-clean-up-and-retention) under
[Deploying from the Docker Hub image](#deploying-from-the-docker-hub-image).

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
`run-dlog-locally/inputs/netty-config.json` (see [Running DLog locally from sources](#running-dlog-locally-from-sources)), and
deployments from the published image override it at run time as described in
[Deploying from the Docker Hub image](#deploying-from-the-docker-hub-image) - the baked-in default carries the demo ingestion
user `client` / `123` and should be replaced before exposing the ingestion port.

### DLog's own logs

DLog sends its own log events into itself, so the Web UI shows what the backend logged under the
service name `dlog`. The events travel inside the process, from the DLog appender of the client
straight to the persistence, without a network connection.

| Where the line is logged | Trace it belongs to |
|---|---|
| HTTP request to the Web UI | One trace per request, named `METHOD URI`, with the IP address of the request and the name of the user while the `login-database` profile is active |
| Invocation of the `@Scheduled` clean-up | One trace per invocation, named `Logs clean-up` |
| Any other thread | One trace per thread name, generated by the client; the index lists it only while `Show no traceId` is checked |

The threads which persist log events keep their events in the local log only. A line logged while
an event is persisted would be persisted again and log again, without end.

To switch this off, remove the `DLogAppender` from the logging configuration of the server: the
packaged `log4j2.xml`, or the file which the `logging.config` property points to.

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
| service name | 39 |
| service version | 30 |
| node IP | 39 |
| node name | 39 |
| action | 128 |
| user | 50 |
| IP | 39 |
| tenant id | 36 |

Server ingestion and persistence:

* At most 10 000 events are in flight between the network and persistence. Beyond that the server
  pauses reading on the connection - TCP backpressure propagates to the client - and resumes once
  at least 1 000 permits are free again. The server never discards events to shed load; slow
  clients are slowed down instead. An event whose persistence fails is logged with its cause chain
  and dropped, while the other events of its batch are still persisted.
* `logs-persist.shards` (default `4`) - number of persist workers/locks, also used to shard the
  trace file streams by trace id.
* `logs-persist.max-batch` (default `100`) - maximum number of events one shard worker persists in
  a single batch.
* Newly persisted events become visible to queries within about 2 seconds: span index updates and
  file flushes are deferred to amortize writes.

Client-side tunables (appender pending-queue threshold and batching, sender retry pacing,
reconnection behavior) are public fields of the client appenders and are documented in
[README-client.md](README-client.md#client-side-tunables).

**NOTE**: The `--max-events` and `--max-message-bytes` parameters of the resilience tool (see
[Testing DLog](README-tests.md)) bound the generated test data only - they are not
server-enforced limits.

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
  `login-oidc` profile instead (see [Installation and configuration](#installation-and-configuration))
* the image runs as a non-root `java` user (uid 1000); log data goes to the `log-data` volume
* how the image is built and published: see [DEVOPS-DOCKERHUB.md](DEVOPS-DOCKERHUB.md)

### Customizing the log ingestion config (netty-config.json)

The published image ships with a default log-ingestion config baked in at
`/home/java/netty-config.json`: the ingestion server listens on port `4223` and accepts the
demo ingestion user `client` / `123` (the same credentials the local stack uses, see
[Send logs from a client](README-tests.md#send-logs-from-a-client)). Change these before exposing port `4223` - anyone holding the
baked-in demo credentials can submit logs into your deployment. The file format is described
in [Ingestion server configuration](#ingestion-server-configuration).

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
startup behavior is described in [Ingestion server configuration](#ingestion-server-configuration).

### Adjusting log clean-up and retention

How much log data a deployment keeps (size cap, age limit, how often the clean-up task runs) is
controlled by application properties, described in
[Logs storage, clean-up and retention](#logs-storage-clean-up-and-retention).
None of them are baked into the image in a fixed form: like any Spring Boot property they can be
overridden from the environment, which is how you tune them when running the published image.
The environment names are the property names with dots and dashes turned into underscores
(Spring Boot relaxed binding):

| Environment variable | Property | Image default |
|---|---|---|
| `MAINTENANCE_MAX_LOGS_SIZE` | `maintenance.max-logs-size` | `10 GB` |
| `MAINTENANCE_CLEANUP_MAXAGE_DAYS` | `maintenance.cleanup.maxage-days` | `45` |
| `MAINTENANCE_CLEANUP_INTERVAL_SECONDS` | `maintenance.cleanup.interval-seconds` | `60` |
| `LOGDATA_STORAGE_BASE_PATH` | `logdata.storage.base-path` | `log-data` (`/home/java/log-data`, the `log_data` volume) |

For example, to keep at most `50 GB` of stored logs, delete traces older than 30 days and check
every 30 seconds:

```yaml
services:
  app:
    # ... everything else as above
    environment:
      MAINTENANCE_MAX_LOGS_SIZE: "50 GB"
      MAINTENANCE_CLEANUP_MAXAGE_DAYS: "30"
      MAINTENANCE_CLEANUP_INTERVAL_SECONDS: "30"
```

Notes:

* the values are read once at startup, so recreate the container after changing them
  (`docker compose up -d --force-recreate app`)
* `MAINTENANCE_MAX_LOGS_SIZE` is a human-readable size: a plain byte count or `<n> KB`/`MB`/`GB`
  with a space before the unit (`"50 GB"`, not `50GB`), and it must be greater than zero; the age
  limit must be more than one day (the application refuses values of one day or less)
* changing `LOGDATA_STORAGE_BASE_PATH` moves where inside the container stored logs are written -
  if you point it away from `/home/java/log-data`, move the volume mount with it, otherwise the
  logs land in the container's writable layer and are lost when the container is recreated
* the clean-up task and the 5-minute storage-size re-calculation share Spring's scheduler; if a
  big deletion pass delays size reporting, raise `SPRING_TASK_SCHEDULING_POOL_SIZE`
  (shipped value `2`)
* each run that deletes something logs a line like `Cleanup deleted 12 traces, freed up 1 GB, ...`
  - check `docker compose logs app` to confirm the settings took effect

### Sizing the deployment for the expected workload

Compute resources from the workload, not from what the container happens to allow. Define the
input variables for your workload, evaluate the derived variables, then apply the resource
formulas - every formula references only variables from these two tables. 

Two example workloads are shown, both with the default 45-day age limit:

Input variables:

| Variable | Meaning | Example 1 | Example 2 |
|---|---|---|---|
| `T` | traces per second (traces/min / 60) | 3.2 | 19.9 |
| `S` | average spans per trace (span rows in the DB) | 1.03 | 4.36 |
| `E` | average events per trace | 2 | 35.6 |
| `J` | average stored JSON bytes per event (message text + ~400 B metadata) | 600 | 600 |
| `D` | average trace duration, seconds | 0.02 | 0.15 |
| `R` | retention, days | 45 | 45 |
| `C` | concurrent ingestion connections (producer nodes * DLog appenders per node) | 150 | 150 |

Derived variables (all resource formulas below reference only these and the inputs):

| Variable | Formula | Example 1 | Example 2 |
|---|---|---|---|
| `EPS` | events per second = `T * E` | 6.4 | 706 |
| `F` | allocated bytes per trace file = `4,096 * ceil(max(400, E * J / 8) / 4,096)` | 4,096 | 4,096 |
| `N` | concurrently open log-file streams = `T * (D + 4)` (a stream closes 2-4 s after its last write) | 13 | 83 |
| `H` | Java heap, GB = `0.75 + EPS / 10,000` | 0.75 | 0.82 |
| `L` | stored logs over retention, GB = `T * 86,400 * R * F / (1024 * 1024 * 1024)` | ~48 | ~295 |
| `DB` | index DB size over retention, GB = `T * S * 86,400 * 700 * R / (1024 * 1024 * 1024)` | ~8.4 | ~220 |
| `DB_DAY` | index DB growth per day, GB = `DB / R` | ~0.19 | ~4.9 |

Resource formulas:

| Resource | Formula | Example 1 | Example 2 |
|---|---|---|---|
| app vCPU | `max(2, ceil(EPS / 3,000))`; +1 if "Log contains" search is used frequently | 2 | 2 |
| `RAM_APP`, GB | `1.25 * (H + 0.0003 * (N + C) + 0.55)` | 1.69, round up to 2 | 1.80, round up to 2 |
| `MaxRAMPercentage` | `H / RAM_APP * 100` | ~38% (of 2 GB) | ~41% (of 2 GB) |
| `MaxDirectMemorySize`, MiB | `max(256, 8 * app vCPU + C / 8 + 64)` | 256 | 256 |
| Postgres vCPU | `max(1, ceil(T * S / 250))` (each span costs ~4-5 statements: lookups, an insert and a deferred update) | 1 | 1 |
| `RAM_DB`, GB | `max(2, 1 + 0.25 * DB_DAY)`, round up to the next instance size (keeps the newest ~6 hours of rows and indexes cached) | 2 | 2.2, round up to 4 |
| `MAINTENANCE_MAX_LOGS_SIZE` | at least `L`, otherwise the size pass, not `R`, limits retention (shipped default `10 GB`) | `48 GB` | `295 GB` |
| log-data volume, GB | `L * 1.5` | ~71 | ~442 |
| DB volume, GB | `DB * 1.5 + 2` (`+ 2` for WAL; SSD-class IOPS) | ~15 | ~331 |
| log-data inodes | `(T * 86,400 + 3,722) * R` (one file per trace plus the per-day folders; verify the filesystem supports it) | ~12.6M | ~77.4M |

## Running DLog locally from sources

The `run-dlog-locally` folder contains everything needed to run DLog locally with Docker:

- a Docker image with the DLog backend (`dlog-webapp` packaged as `app.jar`),
- a `docker compose` stack with PostgreSQL (data storage + DB-based login),
- scripts to (re)build and (re)deploy, and to send logs from a client.

### Prerequisites

- JDK 17
- Maven (only to build the jars)
- Docker with the `docker compose` plugin
- curl (used by the deploy script to wait for the app)

### Quick start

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

To fill the fresh deployment with test data and to verify delivery or measure throughput, see
[Testing a locally running stack](README-tests.md#testing-a-locally-running-stack).

### Stack details

| What | Where |
|---|---|
| Web app | `http://localhost:8080` (container port 8080) |
| Log ingestion | `localhost:4223` (Netty, config: `inputs/netty-config.json`) |
| PostgreSQL | `localhost:9002` (user `dlog` / `pwd1`, db `dlog`) |

The app connects to the database with profiles `db-postgresql,login-database`
(SQL data storage + DB-based authentication). The `users`/`authorities` tables
are created by Liquibase on first startup; the deploy script seeds the `admin`
user afterwards.

### Configuration overrides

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
[Customizing the log ingestion config (netty-config.json)](#customizing-the-log-ingestion-config-netty-configjson).

The log clean-up/retention settings (`maintenance.max-logs-size`,
`maintenance.cleanup.maxage-days` and friends) are application properties rather than compose
settings: to adjust them, add environment entries to the `app` service in `docker-compose.yml`,
the same way deployments from the published image do - see
[Adjusting log clean-up and retention](#adjusting-log-clean-up-and-retention).

### Lifecycle commands

Run from this folder (`run-dlog-locally`):

```bash
docker compose logs -f app     # tail web app logs
docker compose ps              # status
docker compose down            # stop, keep data
docker compose down -v         # stop and wipe all data (DB + stored logs)
docker compose up -d           # start again without rebuilding
./rebuild-and-redeploy.sh --skip-maven  # rebuild image only (reuses built jars)
```

### Troubleshooting

- **Stale jar errors**: the deploy script verifies that `app.jar` contains the
  PostgreSQL driver; if not, run without `--skip-maven`.
- **Port conflicts**: change `HOST_WEB_PORT` / `HOST_INGEST_PORT` /
  `HOST_DB_PORT` and re-run the deploy script (note `run-client.sh` uses
  `HOST_INGEST_PORT` too).
- **App fails to start**: check `docker compose logs app`.
- **`app.jar` inside image is read-only**: by design (`chmod 0500`); log data is
  written to the `log-data` volume.

#### Deployment fails due to liquibase lock acquisition timeout
Liquibase uses database session-level locks (PostgreSQL advisory locks or MySQL/MariaDB named locks)
so a database connection ending releases the migration lock automatically instead of leaving a stale
row in `DATABASECHANGELOGLOCK`. If an older application version is still waiting on that table lock,
first confirm that no application instance is running a migration, then release the stale lock with:

```sql
UPDATE DATABASECHANGELOGLOCK
SET LOCKED = FALSE, LOCKGRANTED = NULL, LOCKEDBY = NULL
WHERE ID = 1;
```
