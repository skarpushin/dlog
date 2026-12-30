# DLog Server: Getting the Binaries

The DLog server ships as the Docker image `skarpushin/dlog`. You can also build the image, or the
runnable jar, from the sources.

## Option 1: Pull the image from Docker Hub

```bash
docker pull skarpushin/dlog:<version>
```

* Take `<version>` from https://hub.docker.com/r/skarpushin/dlog/tags. The tag `latest` tracks the
  newest release.
* A published tag is never overwritten, so every version stays available.

The image contains the backend only, on the base image `amazoncorretto:17.0.17-alpine3.22`. The
JDBC drivers of PostgreSQL and of MariaDB or MySQL are bundled. The database is not part of the
image.

How the image is built and published is described in [DEVOPS-dockerhub.md](DEVOPS-dockerhub.md).

## Option 2: Build from the sources

The build needs JDK 17, Maven and Docker.

### Build the jar

Run from the root of the repository:

```bash
mvn -pl dlog-webapp -am package -Papp-jar -Dskip.unit.tests=true
```

The result is `dlog-webapp/target/app.jar`.

### Build the Docker image

Build the jar first. Then stage it into the build context and build the image with the Dockerfile
of the `run-dlog-locally` folder:

```bash
cp dlog-webapp/target/app.jar run-dlog-locally/inputs/app.jar
docker build --build-arg DLOG_VERSION=<version> -t dlog:<version> run-dlog-locally
```

* `DLOG_VERSION` is written to the label `org.opencontainers.image.version` of the image.
* `HOST_UID` sets the uid of the `java` user of the image. Its default is 1000.

`run-dlog-locally/rebuild-and-redeploy.sh` runs both builds in one go; see
[README-server-running-from-sources.md](README-server-running-from-sources.md). 