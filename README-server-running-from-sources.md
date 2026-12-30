# Running DLog Locally from Sources

The `run-dlog-locally` folder runs DLog locally with Docker, from the sources of the repository:

* a Docker image with the DLog backend (`dlog-webapp` packaged as `app.jar`);
* a `docker compose` stack with PostgreSQL, for the data storage and for the DB-based login;
* scripts to (re)build and (re)deploy, and to send logs from a client.

To deploy DLog for its users instead, start with [README-server.md](README-server.md).

## Prerequisites

* JDK 17
* Maven, to build the jars
* Docker with the `docker compose` plugin
* `curl`, used by the deploy script to wait for the app
* `unzip`, used by the deploy script to check the built jar

## Quick start

```bash
cd run-dlog-locally
./rebuild-and-redeploy.sh
```

The script:

1. builds `dlog-webapp/target/app.jar` and `dlog-resilience/target/dlog-resilience.jar` with Maven
   (`-Papp-jar -Dskip.unit.tests=true`);
2. copies `app.jar` into `inputs/`, the Docker build context;
3. builds the Docker image and starts the stack (`app` and `db`);
4. waits until the web app reports healthy;
5. makes sure that the admin user exists in the database, with the password `pwd1`, and that the
   demo ingestion credential `client` / `123` exists.

Open `http://localhost:8081/` in a browser and log in as `admin` with the password `pwd1`.

To fill the fresh deployment with test data, and to verify delivery or measure throughput, see
[Testing a locally running stack](README-tests.md#testing-a-locally-running-stack).

## Stack details

| What          | Where                                                                      |
|---------------|----------------------------------------------------------------------------|
| Web app       | `http://localhost:8081` (container port 8080)                              |
| Log ingestion | `localhost:4224` (Netty, container port 4223, credential `client` / `123`) |
| PostgreSQL    | `localhost:5433` (user `dlog` / `pwd1`, db `dlog`)                         |

* The host ports differ from the container ports. The stack can therefore run at the same time as
  a backend started from an IDE, which uses the ports 9003, 4223 and 9002 for the same purposes
  (see [docs/running-backend-from-ide.md](docs/running-backend-from-ide.md)).
* The app connects to the database with the profiles `db-postgresql,login-database`.
* The schema is created by Liquibase on the first startup. The deploy script seeds the `admin`
  user and the ingestion credential `client` / `123` afterwards. It adds the credential only while
  no credential of that name exists.

## Configuration overrides

Set these environment variables, or put them into a `.env` file next to `docker-compose.yml`:

| Variable           | Default  | Meaning                                 |
|--------------------|----------|-----------------------------------------|
| `HOST_UID`         | your uid | UID of the `java` user inside the image |
| `HOST_WEB_PORT`    | `8081`   | host port for the web app               |
| `HOST_INGEST_PORT` | `4224`   | host port for log ingestion             |
| `HOST_DB_PORT`     | `5433`   | host port for PostgreSQL                |
| `DLOG_DB_PASSWORD` | `pwd1`   | PostgreSQL password for user `dlog`     |

* The ingestion server of the stack listens on the container port 4223. To use another port, add
  `NETTY_SERVER_PORT` to the `environment` of the `app` service in `docker-compose.yml`, and map
  `HOST_INGEST_PORT` to it.
* The clean-up and retention settings are application properties, not Compose settings. Add them
  to the `environment` of the `app` service in `docker-compose.yml`, the same way a deployment
  does; see [README-server-configuration.md](README-server-configuration.md).

## Lifecycle commands

Run them from the folder `run-dlog-locally`:

```bash
docker compose logs -f app     # tail web app logs
docker compose ps              # status
docker compose down            # stop, keep data
docker compose down -v         # stop and wipe all data (DB + stored logs)
docker compose up -d           # start again without rebuilding
./rebuild-and-redeploy.sh --skip-maven  # rebuild image only (reuses built jars)
```

## Troubleshooting

| Symptom                                 | Cause and action                                                                                                                       |
|-----------------------------------------|----------------------------------------------------------------------------------------------------------------------------------------|
| The deploy script reports a stale jar   | The script checks that `app.jar` contains the PostgreSQL driver. Run it without `--skip-maven`                                         |
| A port conflict                         | Change `HOST_WEB_PORT`, `HOST_INGEST_PORT` or `HOST_DB_PORT` and re-run the deploy script. `run-client.sh` uses `HOST_INGEST_PORT` too |
| The app fails to start                  | Check `docker compose logs app`                                                                                                        |
| `app.jar` inside the image is read-only | By design (`chmod 0500`). Log data is written to the `log-data` volume                                                                 |
