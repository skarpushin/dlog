# Release DLog Web UI image to Docker Hub

The DLog Web UI is published as a Docker image to Docker Hub at
https://hub.docker.com/r/skarpushin/dlog. The image contains the backend
(`dlog-webapp` packaged as `app.jar`) on top of `amazoncorretto:17.0.17-alpine3.22`.
The image is database-agnostic: no database is part of it, the deployer runs their own
database container, and both PostgreSQL and MySQL/MariaDB are supported (see the
"Deploying from the Docker Hub image" section in
[README-server.md](README-server.md#deploying-from-the-docker-hub-image)).

**This is an independent, manual release process.** It does not have to run together with the
Maven Central release (see [DEVOPS-maven.md](DEVOPS-maven.md)): a Central release may include only
`dlog-client` / `dlog-shared` changes that do not affect the Web UI at all, and a Web UI image
may be released without publishing any Maven artifact.

Everything below is automated by `run-dlog-locally/release-to-dockerhub.sh`; this document is
the runbook around it.

### One-time prerequisites

1. The Docker Hub repository exists: https://hub.docker.com/r/skarpushin/dlog (create it as a
   public repository in your namespace; if you publish under a different name, override the
   `DLOG_IMAGE` environment variable of the script).
2. A Docker Hub access token is created (Hub, Account Settings, Security, *New Access Token*,
   Read/Write scope). Prefer a token over the account password.
3. `docker login` succeeds (use the access token as the password).
4. The local machine has JDK 17, Maven, Docker with the `docker compose` plugin, curl and unzip.

### Version and tag policy

* Every release publishes two tags: `<version>` and `latest`.
* `<version>` must be a release version (for example `1.1.0`) and never a `-SNAPSHOT` version.
* `<version>` must match the version in the pom files, because the script builds `app.jar`
  from the current sources and stamps the image with that version. The script refuses to run
  when the two differ.
* Never overwrite an already published `<version>` tag. The script checks Docker Hub and
  refuses to publish if the tag exists; to fix a broken release, publish a new version
  (for example `1.1.1`) instead.
* `latest` always points to the newest release and is expected to be re-pushed on every
  release.

### Per-release checklist

1. **Sync the version**: the script builds `app.jar` from the current working tree, so the
   versions in the pom files must equal `<version>`.

   * For a **joint release** (Maven Central + Docker): run the Docker release right after
     step 4 (`mvn clean deploy -Prelease`) of [DEVOPS-maven.md](DEVOPS-maven.md), while the poms
     are still flipped to the release version and before the version bump (step 5). Nothing in
     the Maven release itself changes.
   * For a **Web UI-only release**: flip the versions in the pom files to the next version,
     commit (for example "Prepare 1.2.0"), release the Docker image (steps 2-5 below), then flip
     the versions back to the next `-SNAPSHOT` and push. No Maven artifacts are published.

2. **Be on the right commit**: the working tree should be clean (or contain only intended
   changes) on the commit you want to publish, because the jar is built from it.

3. **Run the script**:

   ```bash
   cd run-dlog-locally
   ./release-to-dockerhub.sh <version>
   ```

   It will:

   * check the prerequisites and validate `<version>` (the format, not `-SNAPSHOT`, a match with
     the pom version, not already published on Docker Hub);
   * build `dlog-webapp/target/app.jar` with Maven (`-Papp-jar -Dskip.unit.tests=true`) and
     verify that it contains the database drivers (the check looks for the PostgreSQL driver as
     a sanity guard; the MariaDB/MySQL driver is bundled by the same build);
   * stage the jar into `inputs/app.jar` (the Docker build context);
   * build the image `skarpushin/dlog:<version>` + `skarpushin/dlog:latest` (base image
     `amazoncorretto:17.0.17-alpine3.22`, non-root `java` user with uid 1000). The build bakes
     `inputs/netty-config.json` into the image at `/home/java/netty-config.json`: this is the
     default log-ingestion config (ingestion port 4223, demo user `client` / `123`) that
     deployments override at run time as described in
     [README-server.md](README-server.md#customizing-the-log-ingestion-config-netty-configjson);
   * verify that the config was actually baked in: after the build the script checks for
     `/home/java/netty-config.json` inside the image and fails when it is missing (which would
     mean `inputs/` was incomplete);
   * smoke test the exact built image: a throwaway PostgreSQL database and the app container
     run in an isolated Compose project (`dlog-release-smoke`, host ports 18080/19002 by
     default, all resources cleaned up afterwards), and the script waits until
     `/actuator/health` responds. It then asserts from the app logs that the baked config is
     the one in use (ingestion listening on 4223), and starts a second app instance with a
     generated config mounted at a different path plus the `NETTY_SERVER_CONFIG_FILELOCATION`
     environment variable to prove the documented end-user override works (ingestion on 4224,
     the baked 4223 not bound). PostgreSQL is the smoke database purely as a release-time
     sanity check; MySQL/MariaDB deployments consume the very same image;
   * push both tags to Docker Hub.

   Options: `--skip-maven` (reuse an existing `app.jar`), `--no-smoke-test`, `--no-push`
   (build and smoke test locally without pushing; useful as a dry run).

4. **Verify on Docker Hub**: https://hub.docker.com/r/skarpushin/dlog/tags shows `<version>`
   and the updated `latest`, and the image labels contain the version.

5. **Verify from a clean machine**:

   ```bash
   docker pull skarpushin/dlog:<version>
   ```

   Then deploy it with the Compose snippet from
   [README-server.md](README-server.md#deploying-from-the-docker-hub-image), and log in and send
   logs with the client tool to make sure the pipeline works. That snippet uses PostgreSQL;
   verifying the MySQL/MariaDB path is the same procedure with a `mariadb` (or `mysql`) image
   for the `db` service and the database environment variables for it that the same section
   of README-server.md gives.

6. **(Optional) tag the version in git** the same way the Maven release does (`<version>`), or
   with your own convention (for example `webui-<version>`) for Web UI-only releases.

### Troubleshooting

* **`push` denied / unauthorized**: run `docker login` and retry; make sure the access token
  has the Read/Write scope and the repository belongs to your namespace.
* **"already exists on Docker Hub"**: that `<version>` tag was published before. Use a new
  version; never overwrite a published one.
* **Version mismatch with the poms**: flip the versions in the pom files first (see the
  checklist above).
* **Smoke test failure**: the script prints the last log lines of the failing container
  itself (the throwaway smoke containers are removed when it exits). Most often it is a
  database connection problem or busy ports; change the ports via `SMOKE_WEB_PORT` /
  `SMOKE_DB_PORT`.
* **Stale jar**: if `app.jar` does not contain the PostgreSQL driver, the build was stale;
  run the script without `--skip-maven`.
* **"Already published" pre-check missed an existing tag**: the check is best effort; if
  Docker Hub is unreachable it cannot detect an existing tag (the push itself will still fail
  with a clear error). Double-check the tags page after publishing.
