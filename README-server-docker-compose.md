# DLog Server: Docker Compose Example

The example runs the server with a PostgreSQL database. The Web UI listens on the host port `8080`,
and log ingestion listens on the host port `4223`. The users log in through the DLog database.

## Compose file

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
      test: [ "CMD-SHELL", "pg_isready -U dlog -d dlog" ]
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

Replace `pwd1` with your own password before the first start. `POSTGRES_PASSWORD` and
`SPRING_DATASOURCE_PASSWORD` must hold the same value.

Start the stack with `docker compose up -d`, then go on with
[Step 5 of README-server.md](README-server.md#step-5-create-the-first-web-ui-user).

To use a database which exists already, remove the `db` service and the `depends_on` entry, and
point `SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME` and `SPRING_DATASOURCE_PASSWORD` at
it. The database has to be empty; see
[Database](README-server-configuration.md#database).

## Use MariaDB or MySQL

Replace the `db` service, and change two variables of the `app` service:

```yaml
services:
  db:
    image: mariadb:11.7.2
    environment:
      TZ: UTC
      MARIADB_DATABASE: dlog
      MARIADB_USER: dlog
      MARIADB_PASSWORD: pwd1
      MARIADB_ROOT_PASSWORD: pwd1
    volumes:
      - db_data:/var/lib/mysql
    command: mariadbd --character-set-server=utf8 --collation-server=utf8_general_ci
    healthcheck:
      test: ["CMD-SHELL", "healthcheck.sh --connect --innodb_initialized"]
      interval: 5s
      timeout: 5s
      retries: 20

  app:
    # ... everything else as above
    environment:
      SPRING_PROFILES_ACTIVE: db-mariadb,login-database
      SPRING_DATASOURCE_URL: jdbc:mariadb://db:3306/dlog
```

For a stock MySQL server, use the official `mysql` image. It takes the same variables with the
prefix `MYSQL_`, and its health check is `mysqladmin ping`.

## Appendix: ports, volumes and other settings

### Ports

| Server | Port in the container | Host port in the example | To change it |
|---|---|---|---|
| Web UI | `8080` (`server.port`) | `8080` | Set `SERVER_PORT` and map the new port |
| Log ingestion | `4223` (`netty.server.port`) | `4223` | Set `NETTY_SERVER_PORT` and map the new port |
| Database | `5432` (PostgreSQL) or `3306` (MariaDB, MySQL) | Not published | |

The applications which send logs must be able to reach the host port of log ingestion.

Example: log ingestion on the port `4224`.

```yaml
services:
  app:
    # ... everything else as above
    environment:
      NETTY_SERVER_PORT: 4224
    ports:
      - "4224:4224"   # log ingestion
```

### Volumes

The image runs as the non-root user `java`, with the uid 1000. The stored log lines go to
`/home/java/log-data` inside the container. Keep this folder on a
volume. If you move the folder with `LOGDATA_STORAGE_BASE_PATH`, move the volume mount with it.
Otherwise the stored logs land in the writable layer of the container and are lost when the
container is recreated.

### Other settings

Every other setting is a property passed as an environment variable. The variable is named after
the property: `maintenance.max-logs-size` becomes `MAINTENANCE_MAX_LOGS_SIZE`. All properties are
listed in [README-server-configuration.md](README-server-configuration.md).

The server reads its settings once, at startup. Recreate the container after a change:

```bash
docker compose up -d --force-recreate app
```

### Health check of the container

The endpoint `/actuator/health` needs no login, so it fits as the health check of the `app`
service:

```yaml
services:
  app:
    # ... everything else as above
    healthcheck:
      test: ["CMD-SHELL", "wget -q --spider http://localhost:8080/actuator/health || exit 1"]
      interval: 5s
      timeout: 5s
      retries: 24
      start_period: 60s
```
