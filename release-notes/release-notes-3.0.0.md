# DLog 3.0.0

Release notes for changes since [2.1.1](https://github.com/skarpushin/dlog/compare/2.1.1...3.0.0) — all changes are in
the DLog server. `dlog-client`, `dlog-shared` and the way an application logs are unchanged.

## Breaking changes

### DLog 3.0.0 needs an empty database and an empty log-data folder

The whole database schema is created by one Liquibase script, `changes/001.yaml`, which runs on an empty database only.
DLog 3.0.0 does not migrate the database of an earlier version: the application stops at startup with a message when the
database holds the tables of one. The log files which earlier versions stored are not read either. Point DLog 3.0.0 at a
new database and at a new `logdata.storage.base-path` folder, and keep the earlier version on its own database and
folder for as long as its data is needed. A rollback to an earlier version needs that earlier database and folder back,
because an earlier version cannot read the schema or the log files of 3.0.0.

### Log lines are stored in file shards instead of one file per trace

The server stores the text of the log events in file shards, `<base path>/<yyyy-MM-dd>/<xy>/<index>.log`, each holding
the lines of many traces as gzip members, instead of one gzip file per trace. The folder `xy` carries the first two
digits of the index, and a single-digit index gets a leading zero: `2026-12-24/05/05.log` for the index 5,
`2026-12-24/12/123.log` for the index 123. A file shard is closed when it reaches `logdata.storage.shard-max-size`
(default `5 MB`) or when the UTC date changes. A line can be read as soon as it is persisted: until it is written it is
served from memory, whereas earlier it became readable only after the file of its trace was closed, 2 to 4 seconds after
its last line.

The schema drops the column `spans.bucket`, which only the former layout used, and adds one table, `file_shard_blocks`, the
directory of the blocks on disk: one row per trace and block which holds lines of the trace.

The clean-up changes with the layout:

* The size pass deletes the oldest closed file shards. A deleted file shard takes the span rows and the exception
  instances of every trace whose lines were stored only in it, so a trace can lose its older lines while its newer lines
  stay; its page shows the lines which are left.
* The age pass deletes, besides the traces which are too old, every file shard of a date which ended more than
  `maintenance.cleanup.maxage-days` days ago.

Two settings decide how the lines are written: `logdata.storage.block-raw-size` (default `1 MB`), the amount of
uncompressed lines which makes one gzip member, and `logdata.storage.block-max-pending-age-seconds` (default `60`), how
long the oldest pending line may wait for that amount. The Docker image takes the three storage settings as
`LOGDATA_STORAGE_SHARD_MAX_SIZE`, `LOGDATA_STORAGE_BLOCK_RAW_SIZE` and `LOGDATA_STORAGE_BLOCK_MAX_PENDING_AGE_SECONDS`.

`GET /api/traces/{traceId}/spans` no longer returns the field `bucket`.

### Access to log ingestion is configured in the Web UI

The server no longer reads `netty-config.json`: the property `netty.server.config.file-location`, the global and the
per-user IP whitelist and the users of the file are gone. The port of the ingestion server is the application property
`netty.server.port` (default `4223`; in the Docker image the environment variable `NETTY_SERVER_PORT`).

The credentials which allow an application to submit logs are stored in the new table `ingestion_credentials`, as bcrypt
hashes, and managed on the new **Credentials** page of the Web UI (`/ingestion-credentials`), which adds a credential,
changes its password and deletes it. A change applies to every connection which authenticates from then on. A fresh
installation stores no credential, so no application can submit logs until one is added; the Docker image no longer
carries the demo user `client` / `123`. The properties of the client (`dlog.server.user` and `dlog.server.password`)
are unchanged.

### The Web UI role `ROLE_DLOG` is split into `ROLE_DLOG_READ` and `ROLE_DLOG_CONFIGURE`

`ROLE_DLOG` is gone. `ROLE_DLOG_READ` opens the pages which read the stored logs, and `ROLE_DLOG_CONFIGURE` opens the **Own
code packages** and **Credentials** pages and allows `DELETE /api/traces`. The two roles are independent: grant both to a
user who reads and configures. `ROLE_ADMIN` still grants everything. With `login-database`, replace the `authorities` row
of each DLog user accordingly. With `login-oidc`, a claim which contains `DLOG_READ` or `ROLE_DLOG_READ` is mapped to
`ROLE_DLOG_READ`, and one which contains `DLOG_CONFIGURE` or `ROLE_DLOG_CONFIGURE` to `ROLE_DLOG_CONFIGURE`; the former
value `DLOG` is mapped to no role anymore. The menu of a page offers only the pages which the roles of the user open.
