#!/usr/bin/env bash
# Builds the DLog WebUI docker image and releases it to Docker Hub.
#
# This is a standalone, manual release process: it is independent of the Maven
# Central release (see "DEVOPS-maven.md" in the repo root) and can be run on its own
# whenever the Web UI needs to be published. The runbook around this script is
# DEVOPS-DOCKERHUB.md in the repo root.
#
# Usage:
#   ./release-to-dockerhub.sh <VERSION> [--skip-maven] [--no-smoke-test] [--no-push]
#
# Arguments:
#   VERSION           Version to publish (e.g. 1.1.0). Must match the version in
#                     the pom files and must not be a -SNAPSHOT version.
#
# Options:
#   --skip-maven      Reuse previously built jars (only if you know dlog-webapp/target/app.jar
#                     is fresh). By default Maven builds the web app first.
#   --no-smoke-test   Skip the local smoke test of the built image.
#   --no-push         Build and smoke test, but do not push (dry run).
#
# Environment overrides (optional, may also be placed in .env next to this script):
#   DLOG_IMAGE        Docker Hub repository to publish to (default: skarpushin/dlog)
#   SMOKE_WEB_PORT    host port used by the smoke test web app (default: 18080). The
#                     config-override smoke check uses the next port (SMOKE_WEB_PORT + 1)
#   SMOKE_DB_PORT     host port used by the smoke test PostgreSQL (default: 19002)
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"

IMAGE="${DLOG_IMAGE:-skarpushin/dlog}"
SMOKE_WEB_PORT="${SMOKE_WEB_PORT:-18080}"
SMOKE_DB_PORT="${SMOKE_DB_PORT:-19002}"
SMOKE_PROJECT="dlog-release-smoke"
SMOKE_APP="$SMOKE_PROJECT-app"
SMOKE_APP_CUSTOM="$SMOKE_PROJECT-app-custom"

# --- 1. Parse and validate arguments ------------------------------------------
SKIP_MAVEN=0
SMOKE_TEST=1
PUSH=1
VERSION=""
while [ $# -gt 0 ]; do
  case "$1" in
    --skip-maven) SKIP_MAVEN=1 ;;
    --no-smoke-test) SMOKE_TEST=0 ;;
    --no-push) PUSH=0 ;;
    -*)
      echo "ERROR: unknown option '$1'" >&2
      exit 1
      ;;
    *)
      if [ -n "$VERSION" ]; then
        echo "ERROR: unexpected argument '$1'" >&2
        echo "Usage: $0 <VERSION> [--skip-maven] [--no-smoke-test] [--no-push]" >&2
        exit 1
      fi
      VERSION="$1"
      ;;
  esac
  shift
done

if [ -z "$VERSION" ]; then
  echo "Usage: $0 <VERSION> [--skip-maven] [--no-smoke-test] [--no-push]" >&2
  exit 1
fi
if [[ "$VERSION" == *-SNAPSHOT ]]; then
  echo "ERROR: refusing to release a -SNAPSHOT version ('$VERSION')" >&2
  exit 1
fi
if ! [[ "$VERSION" =~ ^[0-9]+\.[0-9]+\.[0-9]+([-._][0-9A-Za-z.-]+)?$ ]]; then
  echo "ERROR: '$VERSION' does not look like a release version (expected e.g. 1.1.0)" >&2
  exit 1
fi

# The jar is built from the current sources, so the image version must equal the
# version in the poms (all pom files always carry the same version, see DEVOPS-maven.md).
POM_VERSION="$(sed -n 's/.*<version>\(.*\)<\/version>.*/\1/p' "$REPO_ROOT/dlog-parent/pom.xml" | head -n1 | tr -d ' \t')"
if [ "$VERSION" != "$POM_VERSION" ]; then
  echo "ERROR: requested VERSION ($VERSION) does not match the version in the poms ($POM_VERSION)." >&2
  echo "       Flip the versions in the pom files first (see DEVOPS-maven.md), so the published image" >&2
  echo "       always matches the version of the app.jar it contains." >&2
  exit 1
fi

# --- 2. Check prerequisites ----------------------------------------------------
if ! command -v docker >/dev/null 2>&1; then
  echo "ERROR: docker is not installed or not on PATH" >&2
  exit 1
fi
if ! docker compose version >/dev/null 2>&1; then
  echo "ERROR: 'docker compose' plugin is not available" >&2
  exit 1
fi
if ! command -v unzip >/dev/null 2>&1; then
  echo "ERROR: unzip is required by this script but was not found on PATH" >&2
  exit 1
fi
if [ "$SMOKE_TEST" = "1" ] && ! command -v curl >/dev/null 2>&1; then
  echo "ERROR: curl is required by the smoke test but was not found on PATH" >&2
  echo "       (install curl, or skip the smoke test with --no-smoke-test)" >&2
  exit 1
fi
if [ "$SKIP_MAVEN" != "1" ] && ! command -v mvn >/dev/null 2>&1; then
  echo "ERROR: mvn is not installed or not on PATH" >&2
  echo "       (install Maven, or reuse existing jars with --skip-maven)" >&2
  exit 1
fi
if ! docker info >/dev/null 2>&1; then
  echo "ERROR: docker daemon is not running" >&2
  exit 1
fi

# --- 3. Refuse to overwrite a version that is already on Docker Hub ------------
# Best effort check: if Docker Hub is unreachable the push itself will fail loudly later.
if docker manifest inspect "$IMAGE:$VERSION" >/dev/null 2>&1; then
  echo "ERROR: $IMAGE:$VERSION already exists on Docker Hub." >&2
  echo "       Never overwrite a published version - release a new version instead." >&2
  exit 1
fi

# --- 4. Build the jar -----------------------------------------------------------
if [ "$SKIP_MAVEN" != "1" ]; then
  echo "==> Building dlog-webapp (fat app.jar via -Papp-jar) with Maven (tests skipped)"
  mvn -f "$REPO_ROOT/pom.xml" -pl dlog-webapp -am -DskipTests package -Papp-jar -Dskip.unit.tests=true
else
  echo "==> Skipping Maven build (--skip-maven), reusing existing artifacts"
fi

APP_JAR="$REPO_ROOT/dlog-webapp/target/app.jar"
if [ ! -f "$APP_JAR" ]; then
  echo "ERROR: $APP_JAR not found. Run the script without --skip-maven" >&2
  exit 1
fi
# Searched off a captured listing, not through a pipe: under `set -o pipefail` the early exit
# of `grep -q` kills the still-writing producer with SIGPIPE and the pipeline reports 141
# although the check passed. The same applies to the `docker logs` checks of the smoke test.
APP_JAR_LISTING="$(unzip -l "$APP_JAR" 2>/dev/null || true)"
if ! grep -q "postgresql" <<<"$APP_JAR_LISTING"; then
  echo "ERROR: $APP_JAR does not contain the PostgreSQL driver." >&2
  echo "       It is probably stale - run the script without --skip-maven" >&2
  exit 1
fi

# --- 5. Stage the jar into the docker build context ------------------------------
echo "==> Staging $APP_JAR into $SCRIPT_DIR/inputs/"
cp -f "$APP_JAR" "$SCRIPT_DIR/inputs/app.jar"

# --- 6. Build the image ----------------------------------------------------------
echo "==> Building $IMAGE:$VERSION (+ latest), HOST_UID=1000"
docker build \
  --build-arg HOST_UID=1000 \
  --build-arg DLOG_VERSION="$VERSION" \
  -t "$IMAGE:$VERSION" \
  -t "$IMAGE:latest" \
  "$SCRIPT_DIR"

# --- 7. Smoke test the exact image that is about to be pushed --------------------
cleanup_smoke() {
  docker rm -f "$SMOKE_APP" >/dev/null 2>&1 || true
  docker rm -f "$SMOKE_APP_CUSTOM" >/dev/null 2>&1 || true
  docker compose -p "$SMOKE_PROJECT" -f "$SCRIPT_DIR/docker-compose.yml" down -v --remove-orphans >/dev/null 2>&1 || true
}

# Never pipe `docker logs` into `grep -q` under `set -o pipefail`: grep exits on the first
# match and kills the still-writing `docker logs` with SIGPIPE, so the pipeline reports 141
# although the line was found (it did so intermittently for the 4224 check). Capture the
# logs first and search the captured text.
container_logs() {
  docker logs "$1" 2>&1 || true
}

# The smoke containers are removed on exit, so a failed check prints the log tail itself -
# a "docker logs <name>" hint would be of no use afterwards. Extra arguments are hint lines.
fail_smoke() {
  local container="$1" message="$2"
  shift 2
  echo "ERROR: smoke test failed - $message" >&2
  for hint in "$@"; do
    echo "       $hint" >&2
  done
  echo "       Last log lines of $container (the smoke containers are removed on exit):" >&2
  docker logs --tail 40 "$container" 2>&1 | sed 's/^/         | /' >&2 || true
  exit 1
}

if [ "$SMOKE_TEST" = "1" ]; then
  trap cleanup_smoke EXIT

  echo "==> Smoke test: starting throwaway PostgreSQL (project '$SMOKE_PROJECT', host port $SMOKE_DB_PORT)"
  HOST_DB_PORT="$SMOKE_DB_PORT" DLOG_DB_PASSWORD=pwd1 \
    docker compose -p "$SMOKE_PROJECT" -f "$SCRIPT_DIR/docker-compose.yml" up -d db

  DB_CONTAINER="$SMOKE_PROJECT-db-1"
  DB_READY=0
  for _ in $(seq 1 60); do
    if [ "$(docker inspect -f '{{.State.Health.Status}}' "$DB_CONTAINER" 2>/dev/null)" = "healthy" ]; then
      DB_READY=1
      break
    fi
    sleep 1
  done
  if [ "$DB_READY" != "1" ]; then
    echo "ERROR: throwaway PostgreSQL did not become healthy in time" >&2
    exit 1
  fi

  echo "==> Smoke test: starting $IMAGE:$VERSION (host port $SMOKE_WEB_PORT)"
  docker run -d --name "$SMOKE_APP" \
    --network "${SMOKE_PROJECT}_default" \
    -p "127.0.0.1:$SMOKE_WEB_PORT:8080" \
    -e TZ=UTC \
    -e SPRING_PROFILES_ACTIVE=db-postgresql,login-database \
    -e SPRING_DATASOURCE_URL="jdbc:postgresql://db:5432/dlog" \
    -e SPRING_DATASOURCE_USERNAME=dlog \
    -e SPRING_DATASOURCE_PASSWORD=pwd1 \
    "$IMAGE:$VERSION" >/dev/null

  HEALTH_URL="http://127.0.0.1:$SMOKE_WEB_PORT/actuator/health"
  echo "==> Smoke test: waiting for $HEALTH_URL"
  READY=0
  for _ in $(seq 1 120); do
    if curl -fsS -o /dev/null "$HEALTH_URL" 2>/dev/null; then
      READY=1
      break
    fi
    sleep 1
  done
  if [ "$READY" != "1" ]; then
    fail_smoke "$SMOKE_APP" "$IMAGE:$VERSION did not become healthy in time."
  fi
  # The Netty ingestion server starts during Spring context startup, so by the time the
  # health endpoint responds the listening line is in the logs. Assert that the image listens
  # on the default ingestion port.
  echo "==> Smoke test: verifying the ingestion server listens on the default port 4223"
  APP_LOGS="$(container_logs "$SMOKE_APP")"
  if ! grep -q ":4223" <<<"$APP_LOGS"; then
    fail_smoke "$SMOKE_APP" "the app did not start the ingestion server on 4223."
  fi
  echo "==> Smoke test passed (image reports healthy against a real PostgreSQL)"

  # Prove the documented end-user override works: the NETTY_SERVER_PORT environment variable
  # (Spring Boot relaxed binding for the netty.server.port property) moves the ingestion server
  # to another port - see README-server.md, "Ingestion server configuration". Shares the throwaway
  # db (its schema is already applied) and runs on host port SMOKE_WEB_PORT + 1.
  CUSTOM_WEB_PORT=$((SMOKE_WEB_PORT + 1))
  echo "==> Smoke test: starting override container (ingestion on 4224 via NETTY_SERVER_PORT, host port $CUSTOM_WEB_PORT)"
  docker run -d --name "$SMOKE_APP_CUSTOM" \
    --network "${SMOKE_PROJECT}_default" \
    -p "127.0.0.1:$CUSTOM_WEB_PORT:8080" \
    -e TZ=UTC \
    -e SPRING_PROFILES_ACTIVE=db-postgresql,login-database \
    -e SPRING_DATASOURCE_URL="jdbc:postgresql://db:5432/dlog" \
    -e SPRING_DATASOURCE_USERNAME=dlog \
    -e SPRING_DATASOURCE_PASSWORD=pwd1 \
    -e NETTY_SERVER_PORT=4224 \
    "$IMAGE:$VERSION" >/dev/null

  READY=0
  for _ in $(seq 1 120); do
    if curl -fsS -o /dev/null "http://127.0.0.1:$CUSTOM_WEB_PORT/actuator/health" 2>/dev/null; then
      READY=1
      break
    fi
    sleep 1
  done
  if [ "$READY" != "1" ]; then
    fail_smoke "$SMOKE_APP_CUSTOM" "override container did not become healthy in time."
  fi
  CUSTOM_LOGS="$(container_logs "$SMOKE_APP_CUSTOM")"
  if ! grep -q ":4224" <<<"$CUSTOM_LOGS"; then
    fail_smoke "$SMOKE_APP_CUSTOM" "override container did not listen on 4224." \
      "The NETTY_SERVER_PORT override did not take effect."
  fi
  if grep -q ":4223" <<<"$CUSTOM_LOGS"; then
    fail_smoke "$SMOKE_APP_CUSTOM" "override container also bound the default 4223" \
      "(e.g. the NETTY_SERVER_PORT variable did not reach the app)."
  fi
  echo "==> Smoke test passed (NETTY_SERVER_PORT override works)"

  cleanup_smoke
  trap - EXIT
else
  echo "==> Skipping smoke test (--no-smoke-test)"
fi

# --- 8. Push ---------------------------------------------------------------------
if [ "$PUSH" = "1" ]; then
  echo "==> Pushing $IMAGE:$VERSION and $IMAGE:latest"
  if ! docker push "$IMAGE:$VERSION"; then
    echo "ERROR: push failed. Are you logged in to Docker Hub? Run: docker login" >&2
    exit 1
  fi
  docker push "$IMAGE:latest"
else
  echo "==> Skipping push (--no-push)"
fi

# --- 9. Summary --------------------------------------------------------------------
if [ "$PUSH" = "1" ]; then
  cat <<EOF

============================================================
 DLog WebUI image released to Docker Hub
============================================================
 Image:        $IMAGE:$VERSION (+ latest)
 Tags page:    https://hub.docker.com/r/$IMAGE/tags
 Verify:       docker pull $IMAGE:$VERSION
 Deploy:       see README-server.md, "Deploying from the Docker Hub image"
 Runbook:      $SCRIPT_DIR/../DEVOPS-DOCKERHUB.md
============================================================
EOF
else
  cat <<EOF

============================================================
 Dry run finished - nothing was pushed (--no-push)
============================================================
 Built locally: $IMAGE:$VERSION (+ latest)
 To release for real, re-run without --no-push
============================================================
EOF
fi
