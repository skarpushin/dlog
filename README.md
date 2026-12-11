# Distributed Logging

This project has a very simplistic and opinionated view on how distributed logging (and some level of observability)
can be implemented in microservice-based software solution.

It follows K.I.S.S. (Keep It Simple Stupid) path. No extra functionality, only bare minimum to find and view logs. While
looking at its WebUI you can see how rough on the edges it is, but you might actually appreciate it :-) as it gives you
quick and easy access to logs, no BS.

## Primary goals

* Provide Developer/Support team with a convenient way to find logs related to some particular incident or request
    * Use case 1: User sends screenshot with an error and you want to find logs related to that particular error
    * Use case 2: User complains about an error, but cannot provide any screenshots or messages for reference
    * Use case 3: Developers needs to investigate odd behavior regarding workflows that span multiple
      microservices/applications
* Must be
    * Just enough to troubleshoot intranet Business Applications
    * Significantly cheaper than ELK, NewRelic, Grafana Loki and similar things in terms of Development and Operations
        * *as a trade-off: it doesn't have to be suitable for "Internet Scale" applications or have all possible "bells
          and whistles"*

## How it works

* Application ...
    * ... will read headers of incoming HTTP requests and inherit provided Trace ID if any
    * ... can define 1 or more (optional) nested Spans as needed for detail troubleshooting
    * ... sends logs to Distributed Log Server (asynchronously, custom Netty-based impl)
* In addition to usual information, each Log can be enriched with:
    * Action (which HTTP command was invoked by user or background scheduler)
    * User
    * Client IP
    * Tenant ID (for multitenant applications)
    * Microservice Name & Version
    * Node/Pod Name & IP
* DLog Web App processes reported logs and
    * Store simple logs index in the DB
    * Store logs contents on disk (compressed)
    * Provide Web UI for navigating logs and reading logs contents

### Heads-up warning on WebUI usage

When performing text search within logs, make sure to add as many filters as possible (service, action, user, etc..)
because there is no full-text index, search is done via reading all logs and performing sub-string search so it is
better to narrow scope as much as possible before running such search.

## Platforms support

As of now it has facilities only for **Java + Spring** applications.

Both major logging backends are supported for event delivery: **Log4j2** (the `DLogAppender` plugin) and
**Logback** (the default Spring Boot logging stack, the `DLogAppenderLogback` appender). Both share the same
async batching dispatch core and expose the same configuration fields; only the logging configuration file
differs (see [Client Java Spring Applications](README-client.md)).

## Project modules

| Module | Purpose |
|---|---|
| `dlog-client` | Client library that Java Spring applications embed to send logs to a DLog server (see [Client Java Spring Applications](README-client.md)) |
| `dlog-shared` | Shared code/APIs for Distributed Logging |
| `dlog-bom` | Bill of Materials - import it into `dependencyManagement` to align all DLog client artifacts to one version (see [Client Java Spring Applications](README-client.md#one-time-configuration)) |
| `dlog-webapp` | DLog backend and WebUI that stores and serves the logs (see [Installation and configuration](README-server.md#installation-and-configuration)) |
| `dlog-resilience` | Command-line executable JAR for resilience and throughput testing (see [Testing DLog](README-tests.md)) |
| `dlog-e2e` | End-to-end tests of client, server, persistence, authentication and UI (see [End-to-end tests](README-tests.md#end-to-end-tests)) |
| `dlog-e2e-logback` | End-to-end test of the Logback client appender against a real server (see [End-to-end tests](README-tests.md#end-to-end-tests)) |
| `run-dlog-locally` | Scripts and Docker stack to run DLog locally (see [Running DLog locally from sources](README-server.md#running-dlog-locally-from-sources)) |

## Documentation

Detailed documentation is split by audience, so each type of information lives in one place:

| Document | Contents |
|---|---|
| [README-server.md](README-server.md) | DLog server (backend & WebUI): installation & configuration (login profiles, database, logs storage and retention, ingestion server configuration, limits), deploying the published Docker Hub image, running DLog locally from sources |
| [README-client.md](README-client.md) | DLog client: integrating `dlog-client` into Java Spring applications (dependencies and BOM, servlet filter, sender configuration, Log4j2/Logback appenders, client-side tunables, custom spans, Trace ID propagation) |
| [README-tests.md](README-tests.md) | Testing DLog: testing a locally running stack, the `dlog-resilience` tool (run modes and parameters, reference file format, verification, measured throughput reference numbers) and the end-to-end test modules |
| [DEVOPS-DOCKERHUB.md](DEVOPS-DOCKERHUB.md) | How the server Docker image is built and published to Docker Hub |
| [DEVOPS-maven.md](DEVOPS-maven.md) | How DLog artifacts are published to Maven Central |
