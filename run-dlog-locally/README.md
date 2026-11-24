# run-dlog-locally

Everything needed to run DLog locally with Docker:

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

1. builds `dlog-webapp/target/app.jar` and `dlog-resilience/target/dlog-resilience.jar` with Maven (`-DskipTests`),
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

It logs into the web UI (`http://localhost:8080`, `admin` / `pwd1` by default),
fetches every referenced trace through the JSON API and prints a summary:
traces checked, missing traces (absolute and % of total) and traces with
mismatched event counts / message lengths / message hashes. Exit code 0 means
nothing was lost or altered; see the dlog-resilience README for all parameters.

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
