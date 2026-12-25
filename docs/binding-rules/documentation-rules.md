# Documentation rules

## Rules

* Write text using proper English language: imagine yourself an English teacher who writes only proper English
  sentences, concise and crisp. It is never OK to sacrifice clarity for brevity.

## Scope

These rules apply to the README and DEVOPS md (Markdown) files:

| File                        | Rules                                                                                                                                                                                                                                                                                                                                |
|-----------------------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `../../README.md`           | An overview/summary which briefly describes the purpose of the project, major constraints, primary use cases, modules and TOC of other reading materials                                                                                                                                                                             |
| `../../README-client.md`    | How to configure client application (that submits logs) to integrate with DLog, and how to embed DLog usage in the code and how to propagate TraceID                                                                                                                                                                                 |
| `../../README-server.md`    | How to install, configure and deploy DLog server (backend & WebUI). Also gives approach on sizing the deployment (assess resources needed for DLog to ingest all incoming events/traces)                                                                                                                                             |
| `../../README-tests.md`     | How to perform load and throughput tests to assess DLog performance on a particualr environment                                                                                                                                                                                                                                      |
| `../../DEVOPS-maven.md`     | Describes actions which are needed to prepare and to perform a deployment to maven                                                                                                                                                                                                                                                   |
| `../../DEVOPS-dockerhub.md` | Describes actions which are needed to prepare and to perform a deployment to dockerhub                                                                                                                                                                                                                                               |
| `../log-events-flow.html`   | A clickable diagram which visually explains how DLog client application supposed to submit log events, how they are scoped, where they're incepted, explains context info like user, action, ip, etc; how they are handled on client side, how they're transmitted and what happens on server; and how they end up on disk and in DB |

Aforementioned files must NOT contain anything else. Update them only if what is described there changes.
