#!/usr/bin/env bash
# Checks the tools FlagPole needs. Required tools fail the check; tools for
# later phases only warn. Prints an install hint for anything missing.
set -uo pipefail

failed=0
ok()   { printf '  \033[32mok\033[0m      %-8s %s\n' "$1" "$2"; }
bad()  { printf '  \033[31mmissing\033[0m %-8s %s\n' "$1" "$2"; failed=1; }
warn() { printf '  \033[33mlater\033[0m   %-8s %s\n' "$1" "$2"; }

# Runs a command with a time limit (macOS has no `timeout`). Returns 124 on timeout.
with_timeout() {
  local secs=$1; shift
  "$@" >/dev/null 2>&1 &
  local pid=$!
  local waited=0
  while kill -0 "$pid" 2>/dev/null; do
    if (( waited >= secs * 10 )); then
      kill "$pid" 2>/dev/null
      wait "$pid" 2>/dev/null
      return 124
    fi
    sleep 0.1
    waited=$((waited + 1))
  done
  wait "$pid"
}

echo "Required now:"

# Java 25: on macOS ask java_home, otherwise use the java on PATH.
java_bin=""
if [[ "$(uname)" == "Darwin" ]] && jh=$(/usr/libexec/java_home -v 25 2>/dev/null); then
  java_bin="$jh/bin/java"
elif command -v java >/dev/null 2>&1 && java -version >/dev/null 2>&1; then
  java_bin=$(command -v java)
fi
java_major=""
if [[ -n "$java_bin" ]]; then
  java_major=$("$java_bin" -XshowSettings:properties -version 2>&1 \
    | awk -F'= ' '/java.specification.version/ {print $2}')
fi
if [[ "$java_major" == "25" ]]; then
  ok java "$("$java_bin" -version 2>&1 | head -1)"
else
  bad java "need JDK 25 (found: ${java_major:-none}). macOS: brew install --cask temurin@25; others: https://adoptium.net"
fi

if command -v docker >/dev/null 2>&1; then
  with_timeout 10 docker info --format '{{.ServerVersion}}'
  rc=$?
  if [[ $rc -eq 0 ]]; then
    ok docker "$(docker --version)"
  elif [[ $rc -eq 124 ]]; then
    bad docker "installed, but the daemon did not answer within 10 s: restart Docker Desktop"
  else
    bad docker "installed, but the daemon is not reachable: start or restart Docker Desktop"
  fi
  if docker compose version >/dev/null 2>&1; then
    ok compose "$(docker compose version)"
  else
    bad compose "Docker Compose v2 missing: https://docs.docker.com/compose/install/"
  fi
else
  bad docker "install Docker Desktop: https://docs.docker.com/get-docker/"
fi

if command -v make >/dev/null 2>&1; then
  ok make "$(make --version | head -1)"
else
  bad make "macOS: xcode-select --install; Debian/Ubuntu: sudo apt install make"
fi

echo "Needed in later phases:"
for t in kind kubectl helm k6; do
  if command -v "$t" >/dev/null 2>&1; then
    ok "$t" "$(command -v "$t")"
  else
    warn "$t" "brew install $t (see docs/setup.md)"
  fi
done

if [[ $failed -ne 0 ]]; then
  echo "Some required tools are missing; see the hints above." >&2
  exit 1
fi
echo "All required tools are present."
