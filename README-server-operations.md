# DLog Server: Operations

## Health check

`GET /actuator/health` needs no login, so it is the address for the health check of a deployment.

* It answers `UP` when the server is ready.
* It reports `DOWN` when the free disk space is below 400 MB (`management.health.diskspace.threshold`).
* Every other address of the server needs a login, `/actuator/env` and `/actuator/scheduledtasks`
  included.

## Read the server logs

```bash
docker compose logs -f app
```

Each clean-up run which deleted something logs a line like
`Cleanup deleted 12 traces and 3 file shards, freed up 1 GB, ...`. Such lines confirm that the
retention settings took effect.

## Apply a configuration change

The server reads its configuration once, at startup. Recreate the container after a change:

```bash
docker compose up -d --force-recreate app
```

The stored log lines live in the `log_data` volume. They survive the recreate.

## Change the version

Published image tags are never overwritten.

### Roll back

Point the `app` service at the previous tag:

```yaml
services:
  app:
    image: skarpushin/dlog:<previous-version>
```

Then start it again:

```bash
docker compose up -d
```

The stored log data lives in the `log-data` volume and survives the redeploy.

### Upgrade

Moving to 3.0.0 is the exception to a redeploy, because it needs an empty database and an empty
`log-data` volume:

* DLog 3.0.0 does not upgrade the database of an earlier version. It cannot read the log files
  which earlier versions stored either.
* Deploy 3.0.0 on a new database and on a new `log-data` volume.
* Keep the previous database and volume until the data of the earlier version is no longer needed.
  An earlier version cannot read the schema or the log files of 3.0.0, so a rollback to it needs
  the earlier database and folder back.

The changes of each version are listed in the [release notes](release-notes/).

## Troubleshooting

| Symptom                                                                                    | Cause and action                                                                                                                                                    |
|--------------------------------------------------------------------------------------------|---------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| The image starts with the profile of a local developer machine and cannot reach a database | `SPRING_PROFILES_ACTIVE` is not set. Set it; see [Profiles](README-server-configuration.md#profiles)                                                                |
| The server stops at startup with a message about the tables of an earlier version          | The database is not empty, and DLog 3.0.0 runs on an empty database only. Deploy on a new database; see [Upgrade](#upgrade)                                         |
| No application can submit logs                                                             | A fresh installation stores no ingestion credential. Add one on the **Credentials** page                                                                            |
| The server refuses the connection of an application                                        | The credentials of the application do not match a stored credential. Give the application the username and the password of a credential of the **Credentials** page |
| The stored logs are gone after the container was recreated                                 | The log-data folder is not on a volume. Mount a volume at `/home/java/log-data`; see [Volumes](README-server-docker-compose.md#volumes)                             |
| The deployment fails due to a Liquibase lock acquisition timeout                           | See [below](#the-deployment-fails-due-to-a-liquibase-lock-acquisition-timeout)                                                                                      |

### The deployment fails due to a Liquibase lock acquisition timeout

Liquibase takes the migration lock as the row of the table `DATABASECHANGELOGLOCK`. The lock is
released when the migration ends. An instance which is killed during its migration leaves the row
locked, and every instance which starts afterwards waits for the lock.

First confirm that no application instance is running a migration. Then release the stale lock:

```sql
UPDATE DATABASECHANGELOGLOCK
SET LOCKED      = FALSE,
    LOCKGRANTED = NULL,
    LOCKEDBY    = NULL
WHERE ID = 1;
```
