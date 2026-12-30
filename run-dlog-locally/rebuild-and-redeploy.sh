#!/usr/bin/env bash
# (Re)builds the DLog backend docker image and (re)deploys the whole stack
# (DLog web app + PostgreSQL) via docker compose.
#
# Usage:
#   ./rebuild-and-redeploy.sh [--skip-maven]
#
# Options:
#   --skip-maven   Reuse previously built jars (only if you know dlog-webapp/target/app.jar
#                  is fresh). By default Maven builds the web app and the client tool first.
#
# Environment overrides (optional, may also be placed in .env next to this script):
#   HOST_UID           UID of the "java" user inside the image (default: your uid)
#   HOST_WEB_PORT      host port for the DLog web app (default: 8081)
#   HOST_INGEST_PORT   host port for the log ingestion endpoint (default: 4224)
#   HOST_DB_PORT       host port for PostgreSQL (default: 5433)
#   DLOG_DB_PASSWORD   PostgreSQL password for user "dlog" (default: pwd1)
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"

SKIP_MAVEN="${SKIP_MAVEN:-0}"
if [ "${1:-}" = "--skip-maven" ]; then
  SKIP_MAVEN=1
fi

if ! command -v docker >/dev/null 2>&1; then
  echo "ERROR: docker is not installed or not on PATH" >&2
  exit 1
fi
if ! docker compose version >/dev/null 2>&1; then
  echo "ERROR: 'docker compose' plugin is not available" >&2
  exit 1
fi
if ! command -v curl >/dev/null 2>&1; then
  echo "ERROR: curl is required by this script but was not found on PATH" >&2
  exit 1
fi

# --- 1. Build the jars -------------------------------------------------------
if [ "$SKIP_MAVEN" != "1" ]; then
  echo "==> Building dlog-webapp (fat app.jar via -Papp-jar) and dlog-resilience with Maven (tests skipped)"
  mvn -f "$REPO_ROOT/pom.xml" -pl dlog-webapp,dlog-resilience -am -DskipTests package -Papp-jar -Dskip.unit.tests=true
else
  echo "==> Skipping Maven build (--skip-maven), reusing existing artifacts"
fi

APP_JAR="$REPO_ROOT/dlog-webapp/target/app.jar"
if [ ! -f "$APP_JAR" ]; then
  echo "ERROR: $APP_JAR not found. Run the script without --skip-maven" >&2
  exit 1
fi
# Searched off a captured listing, not through a pipe: under `set -o pipefail` the early exit
# of `grep -q` kills the still-writing `unzip` with SIGPIPE and the pipeline reports 141
# although the driver was found.
APP_JAR_LISTING="$(unzip -l "$APP_JAR" 2>/dev/null || true)"
if ! grep -q "postgresql" <<<"$APP_JAR_LISTING"; then
  echo "ERROR: $APP_JAR does not contain the PostgreSQL driver." >&2
  echo "       It is probably stale - run the script without --skip-maven" >&2
  exit 1
fi

# --- 2. Stage artifacts into the docker build context ------------------------
echo "==> Staging $APP_JAR into $SCRIPT_DIR/inputs/"
cp -f "$APP_JAR" "$SCRIPT_DIR/inputs/app.jar"

# --- 3. Prepare .env and HOST_UID --------------------------------------------
if [ ! -f "$SCRIPT_DIR/.env" ]; then
  echo "==> Creating $SCRIPT_DIR/.env (used when you run 'docker compose' manually)"
  cat > "$SCRIPT_DIR/.env" <<EOF
HOST_UID=$(id -u)
EOF
fi
export HOST_UID="${HOST_UID:-$(id -u)}"

# --- 4. Build image and deploy the stack -------------------------------------
echo "==> Building docker image (HOST_UID=$HOST_UID)"
docker compose -f "$SCRIPT_DIR/docker-compose.yml" build

echo "==> Deploying stack"
docker compose -f "$SCRIPT_DIR/docker-compose.yml" up -d

# --- 5. Wait until the web app is up (Liquibase migrations completed) --------
WEB_PORT="${HOST_WEB_PORT:-8081}"
HEALTH_URL="http://localhost:$WEB_PORT/actuator/health"
echo "==> Waiting for $HEALTH_URL"
READY=0
for _ in $(seq 1 120); do
  if curl -fsS -o /dev/null "$HEALTH_URL" 2>/dev/null; then
    READY=1
    break
  fi
  sleep 1
done
if [ "$READY" != "1" ]; then
  echo "ERROR: DLog web app did not become healthy in time. Check:" >&2
  echo "       docker compose -f $SCRIPT_DIR/docker-compose.yml logs app" >&2
  exit 1
fi
echo "==> DLog web app is healthy"

# --- 6. Idempotently ensure the local admin user and the demo ingestion credential exist ------
# The schema (users/authorities, ingestion_credentials) is created by Liquibase on app startup,
# which is why this runs only after the health check succeeded. The password of the ingestion
# credential is stored in the format of Spring Security's delegating password encoder, a bcrypt
# hash behind the {bcrypt} prefix, as the Credentials page of the Web UI stores it.
INGEST_PORT="${HOST_INGEST_PORT:-4224}"
docker compose -f "$SCRIPT_DIR/docker-compose.yml" exec -T db psql -v ON_ERROR_STOP=1 -U dlog -d dlog <<'SQL'
INSERT INTO users (username, password, enabled)
VALUES ('admin', '{noop}pwd1', true)
ON CONFLICT (username) DO UPDATE SET password = EXCLUDED.password, enabled = EXCLUDED.enabled;

INSERT INTO authorities (username, authority)
VALUES ('admin', 'ROLE_ADMIN')
ON CONFLICT (username, authority) DO NOTHING;

INSERT INTO ingestion_credentials (username, password_hash)
VALUES ('client', '{bcrypt}$2a$10$7iCKfULA3Pk5LH//ScwMp.cKpFQczmOjI5.l/Rx8RuBTpdLVcOQF.')
ON CONFLICT (username) DO NOTHING;
SQL
echo "==> Admin user ready (admin / pwd1), demo ingestion credential ready (client / 123)"

# --- 7. Summary ---------------------------------------------------------------
cat <<EOF

============================================================
 DLog is running locally
============================================================
 Web app:      http://localhost:$WEB_PORT/
 Login:        admin / pwd1
 Ingest port:  localhost:$INGEST_PORT (user: client / 123, unless changed on the Credentials page)

 Send logs with the bundled client tool:
   $SCRIPT_DIR/run-client.sh --traces 20 --max-events 50

 Handy commands (run inside $SCRIPT_DIR):
   docker compose logs -f app    # tail app logs
   docker compose down           # stop (data is kept)
   docker compose down -v        # stop and WIPE all data
============================================================
EOF
