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
#
# Connection settings default to the local stack; override with env vars:
#   HOST_INGEST_PORT   ingestion port (default: 4223, same as docker-compose.yml)
#   DLOG_CLIENT_USER   ingestion user (default: client)
#   DLOG_CLIENT_PASS   ingestion password (default: 123)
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

exec java -jar "$JAR" "$MODE" \
  --host localhost \
  --port "${HOST_INGEST_PORT:-4223}" \
  --user "${DLOG_CLIENT_USER:-client}" \
  --password "${DLOG_CLIENT_PASS:-123}" \
  "$@"
