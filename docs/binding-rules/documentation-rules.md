# Documentation rules

## Scope

These rules apply to the README and DEVOPS md (Markdown) files:

| File                  | Rules                                                                                                                                                                                    |
|-----------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `../../README.md`           | An overview/summary which briefly describes the purpose of the project, major constraints, primary use cases, modules and TOC of other reading materials                                 |
| `../../README-client.md`    | How to configure client application (that submits logs) to integrate with DLog, and how to embed DLog usage in the code and how to propagate TraceID                                     |
| `../../README-server.md`    | How to install, configure and deploy DLog server (backend & WebUI). Also gives approach on sizing the deployment (assess resources needed for DLog to ingest all incoming events/traces) |
| `../../README-tests.md`     | How to perform load and throughput tests to assess DLog performance on a particualr environment                                                                                          |
| `../../DEVOPS-maven.md`     | Describes actions which are needed to prepare and to perform a deployment to maven                                                                                                       |
| `../../DEVOPS-dockerhub.md` | Describes actions which are needed to prepare and to perform a deployment to dockerhub                                                                                                   |

Aforementioned files must contain anything else.

## Rules

* Write text using proper English language: imagine yourself an English teacher who writes only proper English
  sentences, concise and crisp
