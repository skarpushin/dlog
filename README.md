# Distributed Logging

DLog takes a very simplistic and opinionated approach to distributed logging, and to a basic level
of observability, in microservice-based applications. It follows the K.I.S.S. principle (Keep It
Simple, Stupid) and offers nothing beyond the bare minimum that is needed to find and view logs.
Its Web UI is rough around the edges, but it gives quick and easy access to the logs.

## Primary use cases

DLog gives a development or support team a convenient way to find the logs that belong to a
particular incident or request:

* A user sends a screenshot of an error (with trace id visible), and the team needs the logs of that error.
* A user reports an error but can provide neither a screenshot nor an error message.
* A developer needs to investigate an odd behavior of a workflow that spans several microservices
  or applications.

## Major constraints

DLog has to be just enough to troubleshoot intranet business applications, and it has to be
significantly cheaper than ELK, New Relic, Grafana Loki and similar systems, both in development
and in operations. As a trade-off, it does not have to suit Internet-scale applications or to offer
every possible feature.

DLog supports only **Java + Spring** applications. Both major logging backends can deliver the log
events: **Log4j2** through the `DLogAppender` plugin, and **Logback** (the default logging stack of
Spring Boot) through the `DLogAppenderLogback` appender. The two appenders share the same
asynchronous batching dispatch core and expose the same configuration fields; only the logging
configuration file differs (see [README-client.md](README-client.md)).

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

| Module                      | Purpose                                                                                                                                                                        |
|-----------------------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `dlog-parent`               | Parent POM: dependency management, build plugins and the `release` profile (see [DEVOPS-maven.md](DEVOPS-maven.md))                                                            |
| `dlog-client`               | Client library that Java Spring applications embed to send their logs to a DLog server (see [README-client.md](README-client.md))                                              |
| `dlog-shared`               | Code and DTOs that the client and the server share                                                                                                                             |
| `dlog-bom`                  | Bill of Materials. Import it into `dependencyManagement` to align all DLog client artifacts to one version (see [README-client.md](README-client.md#one-time-configuration))   |
| `dlog-webapp`               | DLog server: the backend and the Web UI that store and serve the logs (see [README-server.md](README-server.md#installation-and-configuration))                                |
| `dlog-resilience`           | Command-line executable JAR for load, resilience and throughput testing (see [README-tests.md](README-tests.md))                                                               |
| `dlog-e2e`                  | End-to-end tests of the client, server, persistence, authentication and UI (see [End-to-end tests](docs/end-to-end-tests.md))                                                  |
| `dlog-e2e-logback`          | End-to-end test of the Logback client appender against a real server (see [End-to-end tests](docs/end-to-end-tests.md))                                                        |
| `run-dlog-locally`          | Scripts and a Docker Compose stack for running DLog locally (see [Running DLog locally from sources](README-server.md#running-dlog-locally-from-sources))                      |
| `run-dlog-locally-postgres` | PostgreSQL in Docker and the log-data folder for running the backend from an IDE (see [Running the backend from an IDE](README-server.md#running-the-backend-from-an-ide))     |
| `run-dlog-locally-mariadb`  | MariaDB in Docker and the log-data folder for running the backend from an IDE (see [Running the backend from an IDE](README-server.md#running-the-backend-from-an-ide))        |

## Documentation

| Document                                             | Contents                                                                                                                          |
|------------------------------------------------------|-----------------------------------------------------------------------------------------------------------------------------------|
| [README-server.md](README-server.md)                 | How to install, configure and deploy the DLog server (backend and Web UI), and how to size a deployment for the expected workload |
| [README-client.md](README-client.md)                 | How to configure a client application to integrate it with DLog, how to use DLog in its code, and how to propagate the trace ID   |
| [README-tests.md](README-tests.md)                   | How to perform load and throughput tests to assess the performance of DLog on a particular environment                            |
| [docs/end-to-end-tests.md](docs/end-to-end-tests.md) | How to run the end-to-end test modules of the codebase                                                                            |
| [DEVOPS-DOCKERHUB.md](DEVOPS-dockerhub.md)           | Actions needed to prepare and perform a deployment to Docker Hub                                                                  |
| [DEVOPS-maven.md](DEVOPS-maven.md)                   | Actions needed to prepare and perform a deployment to Maven Central                                                               |
