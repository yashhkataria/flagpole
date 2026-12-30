#!/usr/bin/env bash
# Measures the server (docs/plan.md, Phase 2): config write latency, and the
# snapshot's size and response time with 1,000 flags; and the SDK (Phase 3): its
# memory, and how long a change takes to reach it. Uses its own database,
# deleted at the end, in the Postgres from `make up`, and its own port.
set -euo pipefail
cd "$(dirname "$0")/.."

DB=flagpole_measure_$$
PORT=${MEASURE_PORT:-18080}
LOG=$(mktemp)
COMPOSE=(docker compose -f deploy/compose.yaml)
pg() { "${COMPOSE[@]}" exec -T postgres psql -q -U "${POSTGRES_USER:-flagpole}" -d postgres -c "$1"; }

./gradlew -q :flagpole-server:bootJar :flagpole-sdk-java:runtimeLibs
pg "CREATE DATABASE $DB"
server=""
cleanup() {
  # `wait` reports the killed server's exit status, which must not end the cleanup.
  if [[ -n $server ]]; then kill "$server" 2>/dev/null || true; wait "$server" 2>/dev/null || true; fi
  pg "DROP DATABASE $DB WITH (FORCE)"
  rm -f "$LOG"
}
trap cleanup EXIT

JAVA=java
[[ "$(uname)" == "Darwin" ]] && JAVA="$(/usr/libexec/java_home -v 25)/bin/java"
POSTGRES_DB=$DB SERVER_PORT=$PORT FLAGPOLE_SEED_DIR=none FLAGPOLE_SNAPSHOT_REFRESH_INTERVAL=1s \
  "$JAVA" -jar flagpole-server/build/libs/flagpole-server-*-SNAPSHOT.jar >"$LOG" 2>&1 &
server=$!
for _ in $(seq 60); do
  curl -sf --max-time 2 "http://127.0.0.1:$PORT/actuator/health/readiness" >/dev/null && break
  kill -0 "$server" 2>/dev/null || { tail -5 "$LOG" >&2; exit 1; }
  sleep 0.5
done

python3 -I scripts/measure_server.py "$PORT"
"$JAVA" -cp "flagpole-sdk-java/build/runtime-libs/*" scripts/MeasureSdk.java "$PORT"
echo "database size afterwards: $("${COMPOSE[@]}" exec -T postgres psql -U "${POSTGRES_USER:-flagpole}" \
  -d postgres -tAc "SELECT pg_size_pretty(pg_database_size('$DB') - pg_database_size('template1'))")"
