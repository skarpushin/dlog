# DLog Server: Limits

DLog imposes few hard limits. This page lists them all.

## One log event

* An event travels to the server as a single zlib-compressed, length-prefixed frame.
* The frame holds at most 64 KiB compressed, and at most 640 KiB after decompression.
* A larger event is rejected by the server's frame decoder and is not stored. The server logs a
  warning.

## Events in flight

* At most 10 000 events are in flight between the network and persistence.
* Beyond that, the server pauses reading on the connection. TCP backpressure propagates to the
  client.
* Reading resumes once at least 1 000 permits are free again.
* The server never discards events to shed load. Slow clients are slowed down instead.
* An event whose persistence fails is logged with its cause chain and dropped. The other events of
  its batch are still persisted.

## Trace model

* Trace and span IDs are strings of up to 10 characters. The database columns are `varchar(10)`.
* The client generates 8-character trace IDs by default, from an alphanumeric alphabet plus `_`.
  The look-alike `O` and `l` are excluded.
* Each trace has one root span. Its ID equals the trace ID, and it has no parent span.
* Child spans reference their parent span ID and form a tree. DLog does not limit their number or
  their nesting depth.
* Events per trace are not limited either. They are appended to the stored lines of the trace. The
  practical bounds are disk space and the retention settings.

## Stored fields

The log message itself is never truncated. It lives in the stored lines of the trace. The other
stored fields are truncated to the widths of the database columns before they are inserted.

| Field           | Kept characters |
|-----------------|-----------------|
| service name    | 39              |
| service version | 30              |
| node IP         | 39              |
| node name       | 39              |
| action          | 128             |
| user            | 50              |
| IP              | 39              |
| tenant ID       | 36              |

## Credentials

* The username of an ingestion credential has at most 50 characters. It is one word without
  whitespace, and no other credential uses it.
* Its password has at most 72 UTF-8 bytes. This is the limit of bcrypt.
* The **Credentials** page rejects anything else.

## Browsing the Web UI

* The index page shows at most 1000 traces per page. The default is 40.
* The `Log contains` search scans at most 20 000 of the newest matching spans. The default is 1000.
* Both values are selected in the top menu row of the index page.
* The live updates of a page are off when the page loads. A page which shows them receives at most
  one update every 500 ms. When more than 10 000 stored changes wait for a page, its stream ends,
  and the browser connects again, which brings the page up to date.
* The live updates of a trace page add events to the page until it holds 20 000 events, the limit
  the page has when it loads. Past it, the live updates stop and the page shows the notice of a
  trace which is too big, with its link to the raw view.

## Visibility of new events

A new trace and its lines can be read as soon as they are persisted. The update of the row of an
existing span, such as its finish time or its exception marker, is written 2 to 4 seconds after the
last event of the span, and after one minute at the latest while the span keeps logging. This
defers the writes of a span which logs often.

The live updates of the index page follow the same timing: a new trace appears as soon as its row
is stored, and a changed row appears when its deferred write lands.

The live updates of a trace page show an event as soon as it is stored, and a new span as soon as
its row is stored; the finish time of a span appears in the tree of spans when its deferred write
lands.

## Settings which bound the stored data

| What is bounded                  | By                                                                         |
|----------------------------------|----------------------------------------------------------------------------|
| The size of the stored log files | `maintenance.max-logs-size`                                                |
| The age of the traces            | `maintenance.cleanup.maxage-days`                                          |
| The health check                 | `/actuator/health` reports `DOWN` when the free disk space is below 400 MB |

Both settings are described under
[Storage and retention](README-server-configuration.md#storage-and-retention), and how they act is
described in [README-server-log-storage.md](README-server-log-storage.md).

## What is not a server limit

* The `--max-events` and `--max-message-bytes` parameters of the resilience tool bound the
  generated test data only. See [README-tests.md](README-tests.md).
* The client-side tunables are public fields of the client appenders: the pending-queue threshold
  and the batching of the appender, the retry pacing of the sender and its reconnection behavior.
  See [README-client.md](README-client.md#client-side-tunables).
* `logs-persist.shards` and `logs-persist.max-batch` tune how events are persisted. See
  [README-server-configuration.md](README-server-configuration.md).
