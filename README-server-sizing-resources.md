# DLog Server: Sizing the Deployment

Compute the resources from the workload, not from what the container happens to allow.

1. Define the input variables of your workload.
2. Evaluate the derived variables.
3. Apply the resource formulas.

Every formula references only variables from the tables below. Two example workloads are shown,
both with the default 45-day age limit.

## Input variables

| Variable | Meaning                                                                     | Example 1 | Example 2 |
|----------|-----------------------------------------------------------------------------|-----------|-----------|
| `T`      | traces per second (traces/min / 60)                                         | 3.2       | 19.9      |
| `S`      | average spans per trace (span rows in the DB)                               | 1.03      | 4.36      |
| `E`      | average events per trace                                                    | 2         | 35.6      |
| `J`      | average stored JSON bytes per event (message text + ~400 B metadata)        | 600       | 600       |
| `R`      | retention, days                                                             | 45        | 45        |
| `C`      | concurrent ingestion connections (producer nodes * DLog appenders per node) | 150       | 150       |

## Derived variables

All resource formulas below reference only these and the inputs.

| Variable | Formula                                                                                                                                                                              | Example 1 | Example 2 |
|----------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|-----------|-----------|
| `EPS`    | events per second = `T * E`                                                                                                                                                          | 6.4       | 708       |
| `H`      | Java heap, GB = `0.75 + EPS / 100,000`                                                                                                                                               | 0.75      | 0.76      |
| `L`      | stored logs over retention, GB = `EPS * 86,400 * R * J / (8 * 1024 * 1024 * 1024)` (the lines of all traces are compressed together, assumed 8:1)                                   | ~1.7      | ~192      |
| `DB`     | index DB size over retention, GB = `T * 86,400 * R * (S * 600 + 450) / (1024 * 1024 * 1024)` (span rows, block directory rows and exception instances, indexes included)         | ~12       | ~221      |
| `DB_DAY` | index DB growth per day, GB = `DB / R`                                                                                                                                               | ~0.28     | ~4.9      |
| `W`      | CPU work of the server, vCPU = `EPS * J / 3,300,000 + T / 3,300`                                                                                                                     | 0.002     | 0.13      |

## Resource formulas

| Resource                    | Formula                                                                                                                | Example 1           | Example 2           |
|-----------------------------|------------------------------------------------------------------------------------------------------------------------|---------------------|---------------------|
| app vCPU                    | `max(2, ceil(W))`; +1 if "Log contains" search is used frequently                                                      | 2                   | 2                   |
| `RAM_APP`, GB               | `1.25 * (H + 0.0003 * C + 0.55)`                                                                                       | 1.68, round up to 2 | 1.69, round up to 2 |
| `MaxRAMPercentage`          | `H / RAM_APP * 100`, with `RAM_APP` rounded up                                                                       | ~38% (of 2 GB)      | ~38% (of 2 GB)      |
| `MaxDirectMemorySize`, MiB  | `max(256, 8 * app vCPU + C / 8 + 64)`                                                                                  | 256                 | 256                 |
| Postgres vCPU               | `max(1, ceil(T / 2,000 + EPS * J / 10,000,000))`                                                                       | 1                   | 1                   |
| `RAM_DB`, GB                | `max(2, 1 + 0.25 * DB_DAY)`, round up to the next instance size (keeps the newest ~6 hours of rows and indexes cached) | 2                   | 2.2, round up to 4  |
| `MAINTENANCE_MAX_LOGS_SIZE` | at least `L`, otherwise the size pass, not `R`, limits retention (shipped default `10 GB`)                             | `10 GB` (above `L`) | `192 GB`            |
| log-data volume, GB         | `1.5 * MAINTENANCE_MAX_LOGS_SIZE` (the cap plus headroom for the shards still written to and for the growth between two clean-up runs) | ~15                 | ~289                |
| DB volume, GB               | `DB * 1.5 + 2` (`+ 2` for WAL; SSD-class IOPS)                                                                         | ~21                 | ~333                |
| log-data inodes             | `L * 1024 / 5 + R * (1 + ceil(L * 1024 / (500 * R)))` (one file per 5 MB file shard; one folder per day and one per hundred file shards of a day) | ~450                | ~39,900             |

The constants of `W`, of the Postgres formula and of `DB` were measured on DLog 3.0.0 with the tool
of [README-tests.md](README-tests.md): about 130 µs of the server's CPU and 105 µs of PostgreSQL's
CPU per trace of one or two events, and far less per event of long traces; 600 B per span row, 200 B
per block directory row and 210 B per exception instance, indexes included. The CPU constants are
six times the measured costs, to allow for slower cloud vCPUs and for CPU which stays free.

## JVM options

The image sets both JVM options through the `JAVA_TOOL_OPTIONS` environment variable:
`-XX:MaxRAMPercentage=40 -XX:MaxDirectMemorySize=256m`. Override the variable to apply the values
which the formulas produce for your deployment.
