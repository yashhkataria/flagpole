#!/usr/bin/env bash
# Runs two servers on the same Postgres and Redis behind HAProxy, to see changes
# cross from one to the other and apps survive losing one. Needs `make up`.
# Ctrl+C stops all three. The servers listen on localhost only, which Docker
# Desktop's containers can reach; on Linux, set SERVER_ADDRESS to the address of
# the docker0 bridge.
set -euo pipefail
cd "$(dirname "$0")/.."

export PROXY_PORT=${PROXY_PORT:-8090} REPLICA_A_PORT=${REPLICA_A_PORT:-8091} REPLICA_B_PORT=${REPLICA_B_PORT:-8092}
LOGS=build/replicas
COMPOSE=(docker compose -f deploy/compose.yaml --profile replicas)
JAVA=java
[[ "$(uname)" == "Darwin" ]] && JAVA="$(/usr/libexec/java_home -v 25)/bin/java"

mkdir -p "$LOGS"
./gradlew -q :flagpole-server:bootJar
cp flagpole-server/build/libs/flagpole-server-*-SNAPSHOT.jar "$LOGS/server.jar" # later builds don't disturb it

pids=()
cleanup() {
  trap - EXIT INT TERM
  "${COMPOSE[@]}" rm -sf proxy >/dev/null 2>&1 || true
  for pid in "${pids[@]}"; do kill "$pid" 2>/dev/null || true; done
  wait 2>/dev/null || true
}
trap cleanup EXIT INT TERM

for name in a b; do
  port=$REPLICA_A_PORT
  [[ $name == b ]] && port=$REPLICA_B_PORT
  SERVER_PORT=$port "$JAVA" -jar "$LOGS/server.jar" >"$LOGS/$name.log" 2>&1 &
  pids+=($!)
  echo "server $name: http://127.0.0.1:$port  (pid $!, log $LOGS/$name.log)"
done
for port in "$REPLICA_A_PORT" "$REPLICA_B_PORT"; do
  for _ in $(seq 120); do
    curl -sf --max-time 1 "http://127.0.0.1:$port/actuator/health/readiness" >/dev/null && continue 2
    sleep 0.25
  done
  echo "the server on port $port didn't start; see $LOGS" >&2
  exit 1
done
"${COMPOSE[@]}" up -d proxy
echo
echo "Both behind http://127.0.0.1:$PROXY_PORT (dashboard and SDKs). Try killing one:  kill ${pids[0]}"
echo "Ctrl+C stops everything."
wait
