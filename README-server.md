# DLog Server (Backend and Web UI)

The DLog server is the `dlog-webapp` module: the backend that stores reported logs and provides the
Web UI for navigating and reading them. 
## Installation and configuration

### Login profile

The DLog server keeps authorization independent from the authentication provider. The whole Web UI
is accessible to users granted `ROLE_ADMIN`. Two independent roles grant parts of it:
`ROLE_DLOG_READ` opens the pages which read the stored logs, and `ROLE_DLOG_CONFIGURE` opens the
pages which configure the own code packages and the ingestion credentials, and allows
`DELETE /api/traces`. A user who reads and configures needs both roles, and the menu of a page
offers only the pages which the roles of the user open. Prefer the DLog roles when the
authentication provider allows granular permissions configuration and the wide admin role would be
inappropriate. Activate exactly one of the following Spring profiles when running the
application:

* `login-database`: Spring Security form login backed by the DLog database. The database migration
  creates the standard `users` and `authorities` tables used by `JdbcUserDetailsManager`. Store
  passwords in the delegating password encoder format (for example, `{bcrypt}...`) and grant access
  by inserting `ROLE_ADMIN`, `ROLE_DLOG_READ` or `ROLE_DLOG_CONFIGURE` into `authorities`. The
  first user has to be created by hand; see [Database profile](#database-profile). Only the
  profiles of a local developer machine create an account themselves; see
  [Running the backend from an IDE](#running-the-backend-from-an-ide).
* `login-oidc`: OAuth 2.0/OIDC browser login. Configure a client registration using the Spring Boot
  properties `spring.security.oauth2.client.registration` and
  `spring.security.oauth2.client.provider`. The login callback URL is
  `/login/oauth2/code/{registrationId}`. A claim named in `dlog.security.oidc.group-claims`
  (`groups`, `cognito:groups` and `roles` in the shipped `application.properties`) that
  contains `ADMIN` or `ROLE_ADMIN` is mapped to `ROLE_ADMIN`, `DLOG_READ` or `ROLE_DLOG_READ` to
  `ROLE_DLOG_READ`, and `DLOG_CONFIGURE` or `ROLE_DLOG_CONFIGURE` to `ROLE_DLOG_CONFIGURE`.

Do not activate both login profiles. The application fails during security-chain construction if
more than one login configuration is active.

For example, an OIDC deployment backed by Amazon Cognito can be started with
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

### Database profile

The database schema is managed by Liquibase. The whole schema is created by one script,
`dlog-webapp/src/main/resources/db/changelog/changes/001.yaml`, which
`dlog-webapp/src/main/resources/db/changelog/db.changelog-master.yaml` includes and the application
applies when it starts. Do not copy the old SQL files into the database container: the
application, rather than the database image, owns the schema.

Configure the database with the normal Spring Boot datasource properties. The JDBC URL selects the
database used by Liquibase; the application includes MariaDB and PostgreSQL JDBC drivers. Activate
the matching data-access profile as well:

* `db-mariadb`: MariaDB or MySQL.
* `db-postgresql`: PostgreSQL.

For example, a PostgreSQL deployment can use:

```properties
spring.profiles.active=db-postgresql,login-oidc
spring.datasource.url=jdbc:postgresql://db.example/dlog
spring.datasource.username=dlog
spring.datasource.password=${DLOG_DB_PASSWORD}
spring.liquibase.change-log=classpath:/db/changelog/db.changelog-master.yaml
```

A MariaDB or MySQL deployment uses the `db-mariadb` profile and a `jdbc:mariadb://...` or
`jdbc:mysql://...` URL; the bundled MariaDB driver understands both forms.

For a fresh installation, create an empty database and grant the application user permission to
create tables, indexes, constraints and Liquibase's `DATABASECHANGELOG` tables (on PostgreSQL also
the `pg_trgm` extension). The script creates the complete schema, with all indexes and constraints,
when the application starts. It runs on an empty database only: DLog 3.0.0 does not upgrade the
database of an earlier version, and the application stops at startup with a message when the
database holds the tables of one. Start DLog 3.0.0 on a new database and on a new
`logdata.storage.base-path` folder instead; it cannot read the log files which earlier versions
stored.

With the `login-database` profile, create the first user after the application has started for the
first time:

```sql
INSERT INTO users (username, password, enabled) VALUES ('admin', '{bcrypt}$2a$10$...', true);
INSERT INTO authorities (username, authority) VALUES ('admin', 'ROLE_ADMIN');
```

### Logs storage, clean-up and retention

Log message text is stored as gzip-compressed JSONL lines in file shards under
`logdata.storage.base-path` (default `log-data`), at the path
`<base path>/<yyyy-MM-dd>/<xy>/<index>.log`: the UTC date, then a folder named after the first two
digits of the index, then the file named after the index, which carries a leading zero when it has a
single digit. The index 5 gives `2026-12-24/05/05.log` and the index 123 gives `2026-12-24/12/123.log`.
A file shard holds the lines of many traces: each of the `logs-persist.shards` persist workers writes
its own file shard and closes it when it reaches `logdata.storage.shard-max-size` or the UTC date
changes, so a trace whose lines keep arriving after that spans several file shards. Lines are written
in blocks: a block grows in memory until it holds `logdata.storage.block-raw-size` bytes of lines or
its oldest line is `logdata.storage.block-max-pending-age-seconds` seconds old, then it is compressed
into one gzip member and appended to the file shard. A line can be read as soon as it is persisted,
also while it is still in memory.

The database keeps the span rows and exception tables that the Web UI queries, and the table
`file_shard_blocks`, the block directory: one row per trace and block which holds lines of the
trace, with the position and the compressed size of the block, so that reading a trace decompresses
only the blocks which hold its lines.

A scheduled task runs every `maintenance.cleanup.interval-seconds` seconds (`60` in the shipped
`application.properties`) and applies two clean-up passes:

* **Size pass**: while the stored log files sum up to more than `maintenance.max-logs-size`, the
  oldest closed file shards are deleted until the size is back under the limit. The file shard which
  is still written to is never deleted. Together with a file shard go the span rows and exception
  instances of every trace whose lines were stored only in that shard; a trace which also has lines
  in a newer file shard keeps its rows, and its page shows the lines which are left. File sizes are
  summed as the filesystem reports them. The value is a human-readable size: a plain byte count or
  `<n> KB`/`MB`/`GB` with a space before the unit (1024-based), for example `50 GB` and not
  `50GB`. The property is required (no code default); the shipped `application.properties` sets
  `10 GB`.
* **Age pass**: traces whose root span finished more than `maintenance.cleanup.maxage-days` days
  ago are deleted, and so is every file shard of a date which ended more than that long ago. The
  shipped `application.properties` sets 45 days; the startup check rejects values of one day or
  less, so the smallest usable value is 2.

Deleting a trace removes all its span rows, its exception instance rows and its rows of further
file shards. The task is built to keep up with ingestion:

* Index rows are deleted in batched pages of 500 traces, with a single `DELETE` query per table
  per page; a file shard is deleted with one file operation.
* The size pass starts from the cached folder size instead of re-scanning the folder on every run.
  The cache is seeded once at startup and updated as blocks are written and files are deleted (see
  the `GET /metrics` endpoint), and every run reports the bytes it freed back to that cache, so the
  next run does not delete the same over-the-limit amount again.
* A short `fixedDelay` between runs (they never overlap) bounds how far the backlog can grow.
* Every run which deleted something logs the freed bytes/sec rate.

Clean-up failures are logged as warnings and never stop the application. A failure to delete one
file shard does not affect the others of the run.

The clean-up task and startup folder-size seed share Spring's scheduler:
`spring.task.scheduling.pool.size` (the shipped `application.properties` sets `2`) keeps the seed
from serializing with a running clean-up pass.

When running the published Docker image (or any other container deployment), these properties are
adjusted through environment variables; see
[Adjusting log clean-up and retention](#adjusting-log-clean-up-and-retention) under
[Deploying from the Docker Hub image](#deploying-from-the-docker-hub-image).

### Ingestion server configuration

The Netty server that accepts log events listens on the TCP port `netty.server.port` (`4223` in the
shipped `application.properties`). Like every application property it can be overridden for a
deployment.

Access to this server is granted by the credentials stored in the `ingestion_credentials` table and
managed on the **Credentials** page of the Web UI (`/ingestion-credentials`), which lists them in a
table and lets the user add a credential, change its password and delete it. A client application
submits its logs with the username and the password of a stored credential, which it receives
through its `dlog.server.user` and `dlog.server.password` properties (see
[README-client.md](README-client.md)). The passwords are stored as bcrypt hashes. A credential
which is added, changed or deleted applies to every connection which authenticates from then on, on
every node of the deployment; a connection which authenticated before stays open until it
reconnects.

A fresh installation stores no credential, so no application can submit logs until one is added.
These credentials are separate from the accounts of the Web UI (see
[Database profile](#database-profile)).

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

* Trace and span IDs are strings of up to 10 characters (DB columns are `varchar(10)`). The client
  generates 8-character trace IDs by default from an alphanumeric alphabet plus `_` (the look-alike
  `O` and `l` are excluded).
* Each trace has one root span whose ID equals the trace ID and which has no parent span; child
  spans reference their parent span ID and form a tree. The number and nesting depth of child spans
  per trace is not limited by DLog.
* Events per trace are not limited either: they are appended to the stored lines of the trace. The
  practical bounds are disk space and the retention settings above.
* One event travels as a single zlib-compressed, length-prefixed frame: at most 64 KiB compressed
  and at most 640 KiB after decompression (10x cap). Larger events are rejected by the server's
  frame decoder and are not stored (a warning is logged).

Stored fields are truncated to the database column widths before insert (the log message itself is
never truncated: it lives in the stored lines of the trace):

| Field | Kept characters |
|---|---|
| service name | 39 |
| service version | 30 |
| node IP | 39 |
| node name | 39 |
| action | 128 |
| user | 50 |
| IP | 39 |
| tenant ID | 36 |

Server ingestion and persistence:

* At most 10 000 events are in flight between the network and persistence. Beyond that the server
  pauses reading on the connection, so TCP backpressure propagates to the client, and resumes once
  at least 1 000 permits are free again. The server never discards events to shed load; slow
  clients are slowed down instead. An event whose persistence fails is logged with its cause chain
  and dropped, while the other events of its batch are still persisted.
* `logs-persist.shards` (default `4`): number of persist workers, each with its own lock; the trace
  ID decides which worker stores the lines of a trace, and every worker writes its own file shard.
* `logs-persist.max-batch` (default `100`): maximum number of events one shard worker persists in
  a single batch.
* Newly persisted events become visible to queries within about 2 seconds: span index updates are
  deferred to amortize writes.

Client-side tunables (appender pending-queue threshold and batching, sender retry pacing,
reconnection behavior) are public fields of the client appenders and are documented in
[README-client.md](README-client.md#client-side-tunables).

**Note:** The `--max-events` and `--max-message-bytes` parameters of the resilience tool (see
[README-tests.md](README-tests.md)) bound the generated test data only; they are not
server-enforced limits.

## Deploying from the Docker Hub image

The DLog Web UI image is published to Docker Hub (`skarpushin/dlog`), so you do not have to build
it yourself. It contains the backend only; PostgreSQL runs as a separate container. Point a
`docker-compose.yml` at the published image:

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

* Take `<version>` from https://hub.docker.com/r/skarpushin/dlog/tags; `latest` tracks the newest
  release.
* The database schema (`users`/`authorities`, log index tables) is created by Liquibase on first
  startup; to log in with `login-database` you then need to create an admin user by hand (see
  [Database profile](#database-profile)), or use the `login-oidc` profile instead (see
  [Installation and configuration](#installation-and-configuration)).
* The image carries no ingestion credential. After the first start, log in to the Web UI and add
  the credentials your applications submit their logs with on its **Credentials** page; until then
  no application can submit logs (see
  [Ingestion server configuration](#ingestion-server-configuration)).
* The image runs as a non-root `java` user (uid 1000); log data goes to the `log-data` volume.
* The image is the same for all supported databases: `app.jar` bundles the JDBC drivers of both, and
  the deployer picks the database with two environment variables. **PostgreSQL**:
  `SPRING_PROFILES_ACTIVE: db-postgresql,login-database` and
  `SPRING_DATASOURCE_URL: jdbc:postgresql://db:5432/dlog`. **MySQL / MariaDB**:
  `SPRING_PROFILES_ACTIVE: db-mariadb,login-database` and
  `SPRING_DATASOURCE_URL: jdbc:mariadb://db:3306/dlog` (the bundled MariaDB driver also speaks the
  plain `jdbc:mysql://` protocol, so stock MySQL servers work too).
* Published image tags are never overwritten, so rolling back means deploying a previous tag: point
  the `app` service of your compose file at `skarpushin/dlog:<previous-version>` and run
  `docker compose up -d`. Stored log data lives in the `log-data` volume and survives the
  redeploy. Moving to 3.0.0 is the exception, because it needs an empty database and an empty
  `log-data` volume: keep the previous database and volume until the data of the earlier version is
  no longer needed (see [Database profile](#database-profile)).
* [DEVOPS-DOCKERHUB.md](DEVOPS-dockerhub.md) describes how the image is built and published.

### Changing the ingestion port

The published image listens for log ingestion on port `4223`. To change it, set the
`NETTY_SERVER_PORT` environment variable (Spring Boot relaxed binding for the `netty.server.port`
property) in the `app` service and publish the port accordingly:

```yaml
services:
  app:
    # ... everything else as above
    environment:
      NETTY_SERVER_PORT: 4224
    ports:
      - "4224:4224"   # log ingestion
```

[Ingestion server configuration](#ingestion-server-configuration) describes the port and the
credentials.

### Adjusting log clean-up and retention

Application properties control how much log data a deployment keeps (the size cap, the age limit
and how often the clean-up task runs) and how its lines are stored; they are described in
[Logs storage, clean-up and retention](#logs-storage-clean-up-and-retention). None of them is baked
into the image in a fixed form: like any Spring Boot property they can be overridden from the
environment, which is how you tune them when running the published image. The environment names are
the property names with dots and dashes turned into underscores (Spring Boot relaxed binding):

| Environment variable | Property | Image default |
|---|---|---|
| `MAINTENANCE_MAX_LOGS_SIZE` | `maintenance.max-logs-size` | `10 GB` |
| `MAINTENANCE_CLEANUP_MAXAGE_DAYS` | `maintenance.cleanup.maxage-days` | `45` |
| `MAINTENANCE_CLEANUP_INTERVAL_SECONDS` | `maintenance.cleanup.interval-seconds` | `60` |
| `LOGDATA_STORAGE_BASE_PATH` | `logdata.storage.base-path` | `log-data` (`/home/java/log-data`, the `log_data` volume) |
| `LOGDATA_STORAGE_SHARD_MAX_SIZE` | `logdata.storage.shard-max-size` | `5 MB` |
| `LOGDATA_STORAGE_BLOCK_RAW_SIZE` | `logdata.storage.block-raw-size` | `1 MB` |
| `LOGDATA_STORAGE_BLOCK_MAX_PENDING_AGE_SECONDS` | `logdata.storage.block-max-pending-age-seconds` | `60` |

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

* The values are read once at startup, so recreate the container after changing them
  (`docker compose up -d --force-recreate app`).
* `MAINTENANCE_MAX_LOGS_SIZE`, `LOGDATA_STORAGE_SHARD_MAX_SIZE` and `LOGDATA_STORAGE_BLOCK_RAW_SIZE`
  are human-readable sizes: a plain byte count or `<n> KB`/`MB`/`GB` with a space before the unit
  (`"50 GB"`, not `50GB`), and they must be greater than zero; the age limit must be more than one
  day (the application refuses values of one day or less), and
  `LOGDATA_STORAGE_BLOCK_MAX_PENDING_AGE_SECONDS` must be greater than zero.
* Changing `LOGDATA_STORAGE_BASE_PATH` moves where inside the container stored logs are written. If
  you point it away from `/home/java/log-data`, move the volume mount with it; otherwise the logs
  land in the container's writable layer and are lost when the container is recreated.
* The clean-up task and the start-up calculation of the folder size share Spring's scheduler; if a
  running clean-up pass delays the calculation, raise `SPRING_TASK_SCHEDULING_POOL_SIZE` (the
  shipped value is `2`).
* Each run that deletes something logs a line like
  `Cleanup deleted 12 traces and 3 file shards, freed up 1 GB, ...`; check `docker compose logs app`
  to confirm the settings took effect.

### Sizing the deployment for the expected workload

Compute resources from the workload, not from what the container happens to allow. Define the
input variables for your workload, evaluate the derived variables, then apply the resource
formulas: every formula references only variables from these two tables.

Two example workloads are shown, both with the default 45-day age limit.

Input variables:

| Variable | Meaning | Example 1 | Example 2 |
|---|---|---|---|
| `T` | traces per second (traces/min / 60) | 3.2 | 19.9 |
| `S` | average spans per trace (span rows in the DB) | 1.03 | 4.36 |
| `E` | average events per trace | 2 | 35.6 |
| `J` | average stored JSON bytes per event (message text + ~400 B metadata) | 600 | 600 |
| `R` | retention, days | 45 | 45 |
| `C` | concurrent ingestion connections (producer nodes * DLog appenders per node) | 150 | 150 |

Derived variables (all resource formulas below reference only these and the inputs):

| Variable | Formula | Example 1 | Example 2 |
|---|---|---|---|
| `EPS` | events per second = `T * E` | 6.4 | 706 |
| `H` | Java heap, GB = `0.75 + EPS / 10,000` | 0.75 | 0.82 |
| `L` | stored logs over retention, GB = `EPS * 86,400 * R * J / (8 * 1024 * 1024 * 1024)` (the lines of all traces are compressed together, assumed 8:1) | ~1.7 | ~192 |
| `DB` | index DB size over retention, GB = `T * S * 86,400 * 700 * R / (1024 * 1024 * 1024)` | ~8.4 | ~220 |
| `DB_DAY` | index DB growth per day, GB = `DB / R` | ~0.19 | ~4.9 |

Resource formulas:

| Resource | Formula | Example 1 | Example 2 |
|---|---|---|---|
| app vCPU | `max(2, ceil(EPS / 3,000))`; +1 if "Log contains" search is used frequently | 2 | 2 |
| `RAM_APP`, GB | `1.25 * (H + 0.0003 * C + 0.55)` | 1.68, round up to 2 | 1.77, round up to 2 |
| `MaxRAMPercentage` | `H / RAM_APP * 100` | ~38% (of 2 GB) | ~41% (of 2 GB) |
| `MaxDirectMemorySize`, MiB | `max(256, 8 * app vCPU + C / 8 + 64)` | 256 | 256 |
| Postgres vCPU | `max(1, ceil(T * S / 250))` (each span costs ~4-5 statements: lookups, an insert and a deferred update) | 1 | 1 |
| `RAM_DB`, GB | `max(2, 1 + 0.25 * DB_DAY)`, round up to the next instance size (keeps the newest ~6 hours of rows and indexes cached) | 2 | 2.2, round up to 4 |
| `MAINTENANCE_MAX_LOGS_SIZE` | at least `L`, otherwise the size pass, not `R`, limits retention (shipped default `10 GB`) | `10 GB` (above `L`) | `192 GB` |
| log-data volume, GB | `L * 1.5` | ~2.6 | ~288 |
| DB volume, GB | `DB * 1.5 + 2` (`+ 2` for WAL; SSD-class IOPS) | ~15 | ~331 |
| log-data inodes | `L * 1024 / 5 + R` (one file per 5 MB file shard plus one folder per day) | ~400 | ~39,000 |

The image sets both JVM options through the `JAVA_TOOL_OPTIONS` environment variable
(`-XX:MaxRAMPercentage=40 -XX:MaxDirectMemorySize=256m`); override the variable to apply the values
the formulas produce for your deployment.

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
- unzip (used by the deploy script to check the built jar)

### Quick start

```bash
cd run-dlog-locally
./rebuild-and-redeploy.sh
```

The script:

1. builds `dlog-webapp/target/app.jar` and `dlog-resilience/target/dlog-resilience.jar` with Maven
   (`-Papp-jar -Dskip.unit.tests=true`),
2. copies `app.jar` into `inputs/` (the Docker build context),
3. builds the Docker image and starts the stack (`app` + `db`),
4. waits until the web app reports healthy,
5. ensures that a local admin user and the demo ingestion credential `client` / `123` exist in the
   database.

Open `http://localhost:8081/` in a browser and log in as `admin` with the password `pwd1`.

To fill the fresh deployment with test data and to verify delivery or measure throughput, see
[Testing a locally running stack](README-tests.md#testing-a-locally-running-stack).

### Stack details

| What | Where |
|---|---|
| Web app | `http://localhost:8081` (container port 8080) |
| Log ingestion | `localhost:4224` (Netty, container port 4223, credential `client` / `123`) |
| PostgreSQL | `localhost:5433` (user `dlog` / `pwd1`, db `dlog`) |

The host ports differ from the container ports so that the stack can run at the same time as a
backend started from an IDE, which uses ports 9003, 4223 and 9002 for the same purposes (see
[Running the backend from an IDE](#running-the-backend-from-an-ide)).

The app connects to the database with profiles `db-postgresql,login-database`
(SQL data storage + DB-based authentication). The schema is created by Liquibase on first
startup; the deploy script seeds the `admin` user and the ingestion credential `client` / `123`
afterwards, the credential only while no credential of that name exists.

### Configuration overrides

Set these environment variables (or put them into a `.env` file next to
`docker-compose.yml`) to change defaults:

| Variable | Default | Meaning |
|---|---|---|
| `HOST_UID` | your uid | UID of the `java` user inside the image |
| `HOST_WEB_PORT` | `8081` | host port for the web app |
| `HOST_INGEST_PORT` | `4224` | host port for log ingestion |
| `HOST_DB_PORT` | `5433` | host port for PostgreSQL |
| `DLOG_DB_PASSWORD` | `pwd1` | PostgreSQL password for user `dlog` |

The ingestion server of the stack listens on container port 4223. To use another port, add
`NETTY_SERVER_PORT` to the `environment` of the `app` service in `docker-compose.yml` and map
`HOST_INGEST_PORT` to it. Ingestion credentials are managed on the **Credentials** page of the Web
UI (see [Ingestion server configuration](#ingestion-server-configuration)).

The log clean-up/retention settings (`maintenance.max-logs-size`,
`maintenance.cleanup.maxage-days` and friends) are application properties rather than compose
settings: to adjust them, add environment entries to the `app` service in `docker-compose.yml`,
the same way deployments from the published image do; see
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

- **Stale jar**: the deploy script verifies that `app.jar` contains the PostgreSQL driver; if it
  does not, run the script without `--skip-maven`.
- **Port conflicts**: change `HOST_WEB_PORT` / `HOST_INGEST_PORT` / `HOST_DB_PORT` and re-run the
  deploy script (note that `run-client.sh` uses `HOST_INGEST_PORT` too).
- **App fails to start**: check `docker compose logs app`.
- **`app.jar` inside image is read-only**: by design (`chmod 0500`); log data is written to the
  `log-data` volume.

#### Deployment fails due to a Liquibase lock acquisition timeout

Liquibase uses database session-level locks (PostgreSQL advisory locks or MySQL/MariaDB named locks)
so a database connection ending releases the migration lock automatically instead of leaving a stale
row in `DATABASECHANGELOGLOCK`. If an older application version is still waiting on that table lock,
first confirm that no application instance is running a migration, then release the stale lock with:

```sql
UPDATE DATABASECHANGELOGLOCK
SET LOCKED = FALSE, LOCKGRANTED = NULL, LOCKEDBY = NULL
WHERE ID = 1;
```

## Running the backend from an IDE

The `run-dlog-locally-postgres` and `run-dlog-locally-mariadb` folders serve development: the
backend runs on the host, started from the IDE, and only its database runs in Docker. Each folder
holds the `docker compose` file of one database and the `log-data` folder for the log files that the
backend stores while it uses that database.

```bash
cd run-dlog-locally-postgres   # or run-dlog-locally-mariadb
docker compose up -d
```

Then start the main class `org.dlog.webapp.DLogWebApp` of the `dlog-webapp` module from the IDE.

| Active profile | Database | Log files |
|---|---|---|
| `localdev-postgresql` (the default) | PostgreSQL, `localhost:9002` (user `dlog` / `pwd1`, db `dlog`) | `run-dlog-locally-postgres/log-data` |
| `localdev-mariadb` | MariaDB, `localhost:3307` (user `root` / `pwd1`, db `dlog`) | `run-dlog-locally-mariadb/log-data` |

Each profile also activates the profiles `localdev`, `secrets`, the matching database profile
(`db-postgresql` or `db-mariadb`) and `login-database`, and connects the backend to that database
and log folder. To switch the database, activate the other profile: with
`--spring.profiles.active=localdev-mariadb` or in the field `Active profiles` of the IDE run
configuration. Both databases can run at the same time. The backend serves the Web UI at
`http://localhost:9003` and listens for log ingestion on `localhost:4223`. The path of the log folder
is relative to the working directory of the run configuration, which IntelliJ IDEA leaves at the
project root unless you set another one, so the project root has to stay the working directory.

A fresh database receives its schema from Liquibase on the first startup, and the backend creates
the Web UI account `admin` with the password `pwd1`, granted `ROLE_ADMIN`, at the same time, so you
can log in at `http://localhost:9003` right away. An account which exists already is left as it is.
The name and the password of the account are the properties `dlog.localdev.admin.username` and
`dlog.localdev.admin.password` of
`dlog-webapp/src/main/resources/application-localdev.properties`. Run `docker compose down` inside
a folder to stop its database (the data is kept) and `docker compose down -v` to wipe it.

No application can submit logs to this backend until you add an ingestion credential on the
**Credentials** page of the Web UI (see
[Ingestion server configuration](#ingestion-server-configuration)); the bundled client tool
submits its logs as `client` with the password `123` (see
[Testing a locally running stack](README-tests.md#testing-a-locally-running-stack)).
