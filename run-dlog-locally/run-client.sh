#!/usr/bin/env bash
# Starts the dlog-resilience client tool against the locally deployed DLog stack.
#
# Usage:
#   ./run-client.sh [generate|verify|throughput] [--extra dlog-resilience arguments]
#
# Examples:
#   ./run-client.sh --traces 20 --max-events 50
#   ./run-client.sh --threads 8 --duration-hours 0.1 --seed 42
#   ./run-client.sh throughput --threads 8 --duration-hours 0.1 --start-rate-eps 5000
#   ./run-client.sh verify --input ./dlog-resilience-reference.jsonl
#
# Connection settings default to the local stack; override with env vars:
#   HOST_INGEST_PORT   ingestion port (default: 4223, same as docker-compose.yml)
#   DLOG_CLIENT_USER   ingestion user (default: client)
#   DLOG_CLIENT_PASS   ingestion password (default: 123)
#   HOST_WEB_PORT      web UI port used by verify (default: 8080, same as docker-compose.yml)
#   DLOG_WEB_URL       web UI base URL used by verify (default: http://localhost:8080)
#   DLOG_WEB_USER      web UI user used by verify (default: admin)
#   DLOG_WEB_PASS      web UI password used by verify (default: pwd1)
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"
JAR="$REPO_ROOT/dlog-resilience/target/dlog-resilience.jar"

if [ ! -f "$JAR" ]; then
  echo "==> $JAR not found, building dlog-resilience with Maven"
  mvn -f "$REPO_ROOT/pom.xml" -pl dlog-resilience -am -DskipTests package
fi

MODE=generate
if [ "$#" -gt 0 ]; then
  case "$1" in
    generate|verify|throughput)
      MODE="$1"
      shift
      ;;
  esac
fi

# verify talks to the Web UI over HTTP, while generate/throughput submit logs
# through the Netty ingestion server, so they need host/port and ingestion
# credentials instead of the Web UI login.
if [ "$MODE" = "verify" ]; then
  exec java -jar "$JAR" "$MODE" \
    --url "${DLOG_WEB_URL:-http://localhost:${HOST_WEB_PORT:-8080}}" \
    --user "${DLOG_WEB_USER:-admin}" \
    --password "${DLOG_WEB_PASS:-pwd1}" \
    "$@"
else
  exec java -jar "$JAR" "$MODE" \
    --host localhost \
    --port "${HOST_INGEST_PORT:-4223}" \
    --user "${DLOG_CLIENT_USER:-client}" \
    --password "${DLOG_CLIENT_PASS:-123}" \
    "$@"
fi
