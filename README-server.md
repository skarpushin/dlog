# DLog Server (Backend and Web UI)

The DLog server is the `dlog-webapp` module: the backend that stores reported logs and provides the
Web UI for navigating and reading them.

A running server has three parts:

* the server itself: a Docker image, or a jar which runs with `java -jar`;
* a database which holds the index: PostgreSQL, MariaDB or MySQL;
* a disk folder which holds the stored log lines.

## Get the server running

Follow the steps below in order. Each step links to a page with the details.

### Step 1: Get the server

Pull the image from Docker Hub, or build the image or the jar from the sources. See
[README-server-getting-binaries.md](README-server-getting-binaries.md).

### Step 2: Prepare the database

Create an empty database, and a user who is allowed to create tables in it. The server creates the
whole schema itself on its first start. See [Database](README-server-configuration.md#database).

DLog 3.0.0 reads neither the database nor the log files of an earlier version. Use a new database
and a new folder for the log lines (see [Upgrade](README-server-operations.md#upgrade)).

### Step 3: Determine the configuration

A deployment is built on these properties:

| Property                                                                               | Default                                                         | What to set                                                                                                |
|----------------------------------------------------------------------------------------|-----------------------------------------------------------------|------------------------------------------------------------------------------------------------------------|
| `spring.profiles.active`                                                               | `localdev-postgresql`, the profile of a local developer machine | One database profile: `db-postgresql` or `db-mariadb`. One login profile: `login-database` or `login-oidc` |
| `spring.datasource.url`, `spring.datasource.username` and `spring.datasource.password` | None                                                            | The connection to the database of Step 2                                                                   |
| `logdata.storage.base-path`                                                            | `log-data`                                                      | A folder on persistent storage for the log lines. In the docker image the default is `/home/java/log-data` |
| `maintenance.max-logs-size` and `maintenance.cleanup.maxage-days`                      | `10 GB` and `45` days                                           | How much log data to keep                                                                                  |

The first two rows are required. The last two have defaults, which you may keep.

The login profile decides how the users of the Web UI log in: `login-database` keeps them in the
DLog database, and `login-oidc` lets them log in through an OAuth 2.0/OIDC provider. See
[Login](README-server-configuration.md#login).

Every other property is optional. Each one is listed with its default in the
[property reference](README-server-configuration.md#property-reference).

### Step 4: Deploy and start the server

Pass the configuration of Step 3 to the server. It can arrive as environment variables, as
command-line arguments or in a properties file; see
[How to pass a property](README-server-configuration.md#how-to-pass-a-property).

Docker Compose is the easiest way to run the image. Copy the example from
[README-server-docker-compose.md](README-server-docker-compose.md), put in the configuration, and
start it with `docker compose up -d`.

Any other way works alike. Publish the ports `8080` (Web UI) and `4223` (log ingestion), and mount
persistent storage at the folder of `logdata.storage.base-path`. Without a container, start the jar
with `java -jar dlog-webapp/target/app.jar`; it reads the same environment variables.

The health endpoint answers `UP` when the server is ready:

```bash
curl http://localhost:8080/actuator/health
```

### Step 5: Create the first Web UI user

Do this step with the `login-database` profile only, once, after the first start:

```sql
INSERT INTO users (username, password, enabled)
VALUES ('admin', '{noop}pwd1', true);
INSERT INTO authorities (username, authority)
VALUES ('admin', 'ROLE_ADMIN');
```

The user is `admin`, and the password is `pwd1`. Replace the password with one of your own. The
prefix `{noop}` stores the password as plain text in the database. To store a hash instead, write
`{bcrypt}` followed by a bcrypt hash of the password.

### Step 6: Add an ingestion credential

Open `http://localhost:8080/` and log in. Open the **Credentials** page and add a credential. A new
installation stores no credential, so no application can submit logs until you add one.

### Step 7: Point your applications at the server

Each application submits its logs to the ingestion port `4223` with the credential of Step 6. The
client holds the address in its properties `dlog.server.host` and `dlog.server.port`, and the
credential in `dlog.server.user` and `dlog.server.password`. See
[README-client.md](README-client.md).

### Step 8: Check that logs arrive

The traces of the applications appear on the index page (`/`) within about 2 seconds. To send test
data with the bundled tool instead, see [README-tests.md](README-tests.md).

## Reading guide

| Document                                                                       | Contents                                                                                 |
|--------------------------------------------------------------------------------|------------------------------------------------------------------------------------------|
| [README-server-getting-binaries.md](README-server-getting-binaries.md)         | The Docker Hub image and its tags; how to build the jar and the image from the sources   |
| [README-server-docker-compose.md](README-server-docker-compose.md)             | An example which runs the server with Docker Compose                                     |
| [README-server-configuration.md](README-server-configuration.md)               | Profiles, login, every property with its default, and the settings managed in the Web UI |
| [README-server-log-storage.md](README-server-log-storage.md)                   | How the log lines are stored and how the clean-up deletes them                           |
| [README-server-limits.md](README-server-limits.md)                             | The hard limits of the server                                                            |
| [README-server-sizing-resources.md](README-server-sizing-resources.md)         | How to compute CPU, memory and disk for the expected workload                            |
| [README-server-operations.md](README-server-operations.md)                     | Health check, logs, configuration changes, rollback, upgrade and troubleshooting         |
| [README-server-running-from-sources.md](README-server-running-from-sources.md) | The local Docker stack built from the sources, for development                           |
| [docs/running-backend-from-ide.md](docs/running-backend-from-ide.md)           | The backend started from an IDE while developing DLog                                    |
