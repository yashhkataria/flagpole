#!/usr/bin/env bash
# Measures the server (docs/plan.md, Phase 2): config write latency, and the
# snapshot's size and response time with 1,000 flags; the SDK (Phase 3): its
# memory, and how long a change takes to reach it, also from another server; and
# the memory of an open stream (Phase 5). Uses its own database,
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
servers=()
cleanup() {
  # `wait` reports the killed servers' exit status, which must not end the cleanup.
  for pid in "${servers[@]}"; do kill "$pid" 2>/dev/null || true; done
  wait 2>/dev/null || true
  pg "DROP DATABASE $DB WITH (FORCE)"
  rm -f "$LOG"
}
trap cleanup EXIT

JAVA_BIN=$(dirname "$(command -v java)")
[[ "$(uname)" == "Darwin" ]] && JAVA_BIN="$(/usr/libexec/java_home -v 25)/bin"
OTHER=$((PORT + 1))
for port in "$PORT" "$OTHER"; do
  # The second one's own poll is far away: only Redis can bring it a change in time.
  POSTGRES_DB=$DB SERVER_PORT=$port FLAGPOLE_SEED_DIR=none FLAGPOLE_SNAPSHOT_REFRESH_INTERVAL=1m \
    "$JAVA_BIN/java" -jar flagpole-server/build/libs/flagpole-server-*-SNAPSHOT.jar >"$LOG" 2>&1 &
  servers+=($!)
  for _ in $(seq 120); do
    curl -sf --max-time 2 "http://127.0.0.1:$port/actuator/health/readiness" >/dev/null && break
    kill -0 "${servers[${#servers[@]}-1]}" 2>/dev/null || { tail -5 "$LOG" >&2; exit 1; }
    sleep 0.25
  done
done

python3 -I scripts/measure_server.py "$PORT"
"$JAVA_BIN/java" -cp "flagpole-sdk-java/build/runtime-libs/*" scripts/MeasureSdk.java "$PORT" "$OTHER"
python3 -I scripts/measure_streams.py "$PORT" "${servers[0]}" "$JAVA_BIN/jcmd"
echo "database size afterwards: $("${COMPOSE[@]}" exec -T postgres psql -U "${POSTGRES_USER:-flagpole}" \
  -d postgres -tAc "SELECT pg_size_pretty(pg_database_size('$DB') - pg_database_size('template1'))")"
