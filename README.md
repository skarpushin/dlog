# Distributed Logging

DLog takes a very simplistic and opinionated approach to distributed logging, and to a basic level
of observability, in microservice-based applications. It follows the K.I.S.S. principle (Keep It
Simple, Stupid) and offers nothing beyond the bare minimum that is needed to find and view logs.
Its Web UI is rough around the edges, but it gives quick and easy access to the logs.

In tests on a developer machine, one instance of the DLog server ingested about 35,000 log events
per second from one application on average, with peaks of about 70,000, and took about 90,000
events per second from four applications together (see
[README-tests.md](README-tests.md#throughput-notes)).

## Primary use cases

DLog gives a development or support team a convenient way to find the logs that belong to a
particular incident, request or a user:

* A user sends a screenshot of an error (with trace id visible), and the team needs the logs of that error.
* A user reports an error but can provide neither a screenshot nor an error message.
* A developer needs to investigate an odd behavior of a workflow that spans several microservices
  or applications.

## Major constraints

DLog supports only **Java + Spring** applications. Both major logging backends can deliver the log
events: **Log4j2** through the `DLogAppender` plugin, and **Logback** (the default logging stack of
Spring Boot) through the `DLogAppenderLogback` appender (see [README-client.md](README-client.md)).

DLog does not scale horizontally (yet). A deployment runs one instance of the server, so DLog is not
intended for Internet-scale or large-scale applications. And yet it could be a good fit for small and
medium-size applications. In tests on a developer machine, an instance with 2 vCPUs and 2 GB of
memory, next to a PostgreSQL instance with 1 vCPU, ingested about 40,000 events per second of long
traces and 10,000 events per second of short traces (see
[README-tests.md](README-tests.md#throughput-notes)). How much it holds is a question of disk
size: 1,000 events per second of 600 bytes fill about 7 GB of log files per day, and the database
grows with the number of traces (see
[README-server-sizing-resources.md](README-server-sizing-resources.md)).

DLog has to be just enough to troubleshoot intranet business applications, and it has to be
significantly cheaper than ELK, New Relic, Grafana Loki and similar systems, both in development
and in operations. As a trade-off, it does not have to suit Internet-scale applications or to offer
every possible feature.

The Web UI has no full-text index. A text search within log contents reads all the logs of the selected scope and
performs a substring search, so add as many filters as possible (service, action, user and so on)
before running such a search.

## How it works

For an interactive diagram that explains how DLog works, see [Diagram](docs/log-events-flow.html). Overview:

* An application reads the headers of its incoming HTTP requests and continues the trace that they
  identify. The application can open nested spans where a detailed troubleshooting needs them, and
  it sends its logs to the DLog server asynchronously through a custom Netty-based implementation.
* Besides the usual information, each log event can carry these insights:
    * the action, which is the HTTP command that a user or a background scheduler invoked;
    * the user;
    * the IP address of the client;
    * the tenant ID, for multitenant applications;
    * the name and the version of the microservice;
    * the name and the IP address of the node or pod.
* The DLog server processes the reported logs. It stores the index of the logs in a database,
  stores the contents of the logs on disk in a compressed form, and provides the Web UI for
  navigating the index and reading the logs.

## Project modules

| Module                      | Purpose                                                                                                                                                                      |
|-----------------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `dlog-parent`               | Parent POM: dependency management, build plugins and the `release` profile (see [DEVOPS-maven.md](DEVOPS-maven.md))                                                          |
| `dlog-client`               | Client library that Java Spring applications embed to send their logs to a DLog server (see [README-client.md](README-client.md))                                            |
| `dlog-shared`               | Code and DTOs that the client and the server share                                                                                                                           |
| `dlog-bom`                  | Bill of Materials. Import it into `dependencyManagement` to align all DLog client artifacts to one version (see [README-client.md](README-client.md#one-time-configuration)) |
| `dlog-webapp`               | DLog server: the backend and the Web UI that store and serve the logs (see [README-server.md](README-server.md))                                                             |
| `dlog-resilience`           | Command-line executable JAR for load, resilience and throughput testing (see [README-tests.md](README-tests.md))                                                             |
| `dlog-e2e`                  | End-to-end tests of the client, server, persistence, authentication and UI (see [End-to-end tests](docs/end-to-end-tests.md))                                                |
| `dlog-e2e-logback`          | End-to-end test of the Logback client appender against a real server (see [End-to-end tests](docs/end-to-end-tests.md))                                                      |
| `run-dlog-locally`          | Scripts and a Docker Compose stack for running DLog locally (see [Running DLog locally from sources](README-server-running-from-sources.md))                                 |
| `run-dlog-locally-postgres` | PostgreSQL in Docker and the log-data folder for running the backend from an IDE (see [Running the backend from an IDE](docs/running-backend-from-ide.md))                   |
| `run-dlog-locally-mariadb`  | MariaDB in Docker and the log-data folder for running the backend from an IDE (see [Running the backend from an IDE](docs/running-backend-from-ide.md))                      |

## Documentation

| Document                                                                       | Contents                                                                                                                                                                                                                      |
|--------------------------------------------------------------------------------|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| [README-server.md](README-server.md)                                           | Steps to get the DLog server (backend and Web UI) up and running, with links to the pages below                                                                                                                               |
| [README-server-getting-binaries.md](README-server-getting-binaries.md)         | Where to get the server: the Docker Hub image and its tags, or the jar and the image built from the sources                                                                                                                   |
| [README-server-docker-compose.md](README-server-docker-compose.md)             | An example of running the server with Docker Compose                                                                                                                                                                          |
| [README-server-configuration.md](README-server-configuration.md)               | All configuration options: profiles, login and roles, every property with its default, and the settings managed in the Web UI                                                                                                 |
| [README-server-log-storage.md](README-server-log-storage.md)                   | How the server stores log lines, and how the clean-up deletes them                                                                                                                                                            |
| [README-server-limits.md](README-server-limits.md)                             | The hard limits of the server                                                                                                                                                                                                 |
| [README-server-sizing-resources.md](README-server-sizing-resources.md)         | How to compute CPU, memory and disk for the expected workload                                                                                                                                                                 |
| [README-server-operations.md](README-server-operations.md)                     | Health check, logs, configuration changes, rollback, upgrade and troubleshooting                                                                                                                                              |
| [README-server-running-from-sources.md](README-server-running-from-sources.md) | The local Docker stack built from the sources, for development                                                                                                                                                                |
| [README-client.md](README-client.md)                                           | How to configure a client application to integrate it with DLog, how to use DLog in its code, and how to propagate the trace ID                                                                                               |
| [README-tests.md](README-tests.md)                                             | How to perform load and throughput tests to assess the performance of DLog on a particular environment                                                                                                                        |
| [docs/log-events-flow.html](docs/log-events-flow.html)                         | A clickable diagram which visually explains how an application submits log events, how they are handled on its side, how they are transmitted and what happens on the server, and how they end up on disk and in the database |
| [docs/index-page-live-updates-flow.html](docs/index-page-live-updates-flow.html) | A clickable diagram which visually explains how the Web UI index page shows the traces which arrive or change while the page is shown: what the browser opens, which of them fit the filters, how the table is updated, and the limits |
| [docs/trace-page-live-updates-flow.html](docs/trace-page-live-updates-flow.html) | A clickable diagram which visually explains how the Web UI trace page shows the events and spans which a trace stores while the page is shown: how the stream resumes, how the page is brought up to date, how each change reaches it, and the limits |
| [release-notes/](release-notes/)                                               | Release notes: the changes of each version which affect how end-user applications use DLog                                                                                                                                    |
| [docs/running-backend-from-ide.md](docs/running-backend-from-ide.md)           | How to run the backend from an IDE while developing DLog                                                                                                                                                                      |
| [docs/end-to-end-tests.md](docs/end-to-end-tests.md)                           | How to run the end-to-end test modules of the codebase                                                                                                                                                                        |
| [docs/binding-rules/](docs/binding-rules/)                                     | Binding rules for writing code, SQL and documentation in this repository                                                                                                                                                      |
| [DEVOPS-dockerhub.md](DEVOPS-dockerhub.md)                                     | Actions needed to prepare and perform a deployment to Docker Hub                                                                                                                                                              |
| [DEVOPS-maven.md](DEVOPS-maven.md)                                             | Actions needed to prepare and perform a deployment to Maven Central                                                                                                                                                           |
