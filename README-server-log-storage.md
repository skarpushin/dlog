# DLog Server: Log Storage and Retention

DLog keeps the index of the logs in the database. It keeps the text of the log lines in files on
disk.

## Where the log lines are stored

* The lines are stored as gzip-compressed JSONL, in file shards under `logdata.storage.base-path`
  (default `log-data`).
* The path of a file shard is `<base path>/<yyyy-MM-dd>/<xy>/<index>.log`: the UTC date, then a
  folder named after the first two digits of the index, then the file named after the index.
* The index 5 gives `2026-12-24/05/05.log`; a single-digit index gets a leading zero. The index 123
  gives `2026-12-24/12/123.log`.
* Each of the `logs-persist.shards` persist workers writes its own file shard.
* A file shard holds the lines of many traces. It closes when it reaches
  `logdata.storage.shard-max-size`, or when the UTC date changes. A trace whose lines keep arriving
  after that spans several file shards.
* A line can be read as soon as it is persisted, also while it is still in memory.

## Blocks

The lines are written in blocks.

* A block grows in memory until it holds `logdata.storage.block-raw-size` bytes of lines, or until
  its oldest line is `logdata.storage.block-max-pending-age-seconds` seconds old.
* Then the block is compressed into one gzip member and appended to the file shard.

## What the database keeps

* The span rows and the exception tables which the Web UI queries.
* The table `file_shard_blocks`, the block directory. It holds one row per trace and block which
  holds lines of the trace, with the position and the compressed size of the block. Reading a trace
  decompresses only the blocks which hold its lines.

## Clean-up and retention

A scheduled task runs every `maintenance.cleanup.interval-seconds` seconds (default `60`) and
applies two passes:

| Pass      | Setting                                          | What it deletes                                                                                                                      |
|-----------|--------------------------------------------------|--------------------------------------------------------------------------------------------------------------------------------------|
| Size pass | `maintenance.max-logs-size` (default `10 GB`)    | While the stored log files sum up to more than the limit, the oldest closed file shards, until the size is back under the limit      |
| Age pass  | `maintenance.cleanup.maxage-days` (default `45`) | The traces whose root span finished more than that many days ago, and every file shard of a date which ended more than that long ago |

Rules of the clean-up:

* The file shard which is still written to is never deleted.
* Together with a file shard go the span rows and exception instances of every trace whose lines
  were stored only in that shard. A trace which also has lines in a newer file shard keeps its
  rows, and its page shows the lines which are left.
* Deleting a trace removes all its span rows, its exception instance rows and its rows of further
  file shards.
* The sizes are summed as the filesystem reports them.
* A failure is logged as a warning and never stops the application. A failure to delete one file
  shard does not affect the others of the run.
* Every run which deleted something logs a line, for example
  `Cleanup deleted 12 traces and 3 file shards, freed up 1 GB, ...`.

## Appendix: how the clean-up keeps up with ingestion

The task is built to keep up with ingestion:

* Index rows are deleted in batched pages of 500 traces, with a single `DELETE` query per table per
  page. A file shard is deleted with one file operation.
* The size pass starts from the cached folder size instead of re-scanning the folder on every run.
  The cache is seeded once at startup and updated as blocks are written and files are deleted (see
  the **Metrics** page of the Web UI, `/metrics`). Every run reports the bytes it freed back to that
  cache, so the next run does not delete the same over-the-limit amount again.
* A short `fixedDelay` between runs, which never overlap, bounds how far the backlog can grow.
* The clean-up task and the startup folder-size seed share Spring's scheduler.
  `spring.task.scheduling.pool.size` (default `2`) keeps the seed from serializing with a running
  clean-up pass.
