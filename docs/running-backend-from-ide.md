# Running the Backend from an IDE

The `run-dlog-locally-postgres` and `run-dlog-locally-mariadb` folders serve development: the
backend runs on the host, started from the IDE, and only its database runs in Docker. Each folder
holds the `docker compose` file of one database and the `log-data` folder for the log files that the
backend stores while it uses that database. The ways of running DLog for its users are described in
[README-server.md](../README-server.md).

```bash
cd run-dlog-locally-postgres   # or run-dlog-locally-mariadb
docker compose up -d
```

Then start the main class `org.dlog.webapp.DLogWebApp` of the `dlog-webapp` module from the IDE.

| Active profile                      | Database                                                       | Log files                            |
|-------------------------------------|----------------------------------------------------------------|--------------------------------------|
| `localdev-postgresql` (the default) | PostgreSQL, `localhost:9002` (user `dlog` / `pwd1`, db `dlog`) | `run-dlog-locally-postgres/log-data` |
| `localdev-mariadb`                  | MariaDB, `localhost:3307` (user `root` / `pwd1`, db `dlog`)    | `run-dlog-locally-mariadb/log-data`  |

Each profile also activates the profiles `localdev`, `secrets`, the matching database profile (`db-postgresql` or
`db-mariadb`) and `login-database`, and connects the backend to that database
and log folder. To switch the database, activate the other profile: with
`--spring.profiles.active=localdev-mariadb` or in the field `Active profiles` of the IDE run
configuration. Both databases can run at the same time. The backend serves the Web UI at
`http://localhost:9003` and listens for log ingestion on `localhost:4223`. The path of the log
folder is relative to the working directory of the run configuration, which IntelliJ IDEA leaves at
the project root unless you set another one, so the project root has to stay the working directory.

A fresh database receives its schema from Liquibase on the first startup, and the backend creates
the Web UI account `admin` with the password `pwd1`, granted `ROLE_ADMIN`, at the same time, so you
can log in at `http://localhost:9003` right away. An account which exists already is left as it is.
The name and the password of the account are the properties `dlog.localdev.admin.username` and
`dlog.localdev.admin.password` of
`dlog-webapp/src/main/resources/application-localdev.properties`. Run `docker compose down` inside
a folder to stop its database (the data is kept) and `docker compose down -v` to wipe it.

No application can submit logs to this backend until you add an ingestion credential on the **Credentials** page of the
Web UI (see
[Ingestion credentials](../README-server-configuration.md#ingestion-credentials)); the bundled
client tool submits its logs as `client` with the password `123` (see
[Testing a locally running stack](../README-tests.md#testing-a-locally-running-stack)).
