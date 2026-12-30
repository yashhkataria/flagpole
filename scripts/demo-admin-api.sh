#!/usr/bin/env bash
# Walks one flag through its life with curl, in a project called "demo":
# create, edit, evaluate, switch off, undo, history, archive. Needs `make up` and
# `make server`, plus curl and jq.
set -euo pipefail

SERVER=${FLAGPOLE_URL:-http://127.0.0.1:8080}
API=$SERVER/api/v1/projects
FLAG=new-checkout-$(date +%s)

step() { printf '\n\033[1m%s\033[0m\n' "$1"; }
# call METHOD URL [BODY] [curl options...]: fails with the server's answer on an error.
call() {
  local method=$1 url=$2 body=${3:-}
  shift $(( $# > 3 ? 3 : $# ))
  local args=(-sS --max-time 10 --fail-with-body -X "$method" -H 'X-Actor: demo-script' "$@")
  [[ -n $body ]] && args+=(-H 'Content-Type: application/json' -d "$body")
  curl "${args[@]}" "$url"
}
evaluate() { # evaluate USER PLATFORM
  call POST "$API/demo/evaluate" "$(jq -n --arg f "$FLAG" --arg u "$1" --arg p "$2" \
    '{flagKey: $f, env: "dev", context: {userId: $u, attributes: {platform: $p}}}')" \
    | jq -c '{value, variation, reason, ruleId}'
}

curl -sf --max-time 5 "$SERVER/actuator/health" >/dev/null \
  || { echo "The server isn't answering at $SERVER; run 'make up' and 'make server' first." >&2; exit 1; }

step "Project \"demo\" (created on the first run)"
if ! call GET "$API" | jq -e 'any(.[]; .key == "demo")' >/dev/null; then
  call POST "$API" '{"key": "demo", "name": "Demo"}' >/dev/null
fi
call GET "$API/demo/environments" | jq -c .

step "Create $FLAG (off everywhere)"
call POST "$API/demo/flags" "$(jq -n --arg k "$FLAG" '{key: $k, type: "boolean",
  description: "New checkout page",
  variations: [{key: "off", value: false}, {key: "on", value: true}]}')" \
  | jq -c '{key, version, dev: .environments.dev}'

step "Edit dev: on for Android users and for yash"
call PUT "$API/demo/flags/$FLAG/environments/dev" '{"enabled": true, "offVariation": "off",
  "targets": {"on": ["yash"]},
  "rules": [{"id": "android", "conditions": [
      {"attribute": "platform", "operator": "in", "values": ["android"]}],
    "serve": {"variation": "on"}}],
  "fallthrough": {"variation": "off"}}' -H 'If-Match: "1"' | jq -c '{version, enabled: .config.enabled}'

step "Evaluate: yash on ios, user-1 on android, user-2 on ios"
evaluate yash ios
evaluate user-1 android
evaluate user-2 ios

step "Edit with an old version: refused, nothing is overwritten"
call PUT "$API/demo/flags/$FLAG/environments/dev" \
  '{"enabled": true, "offVariation": "off", "fallthrough": {"variation": "on"}}' \
  -H 'If-Match: "1"' | jq -c '{status, detail, currentVersion}' || true

step "Kill switch: off for everyone"
call POST "$API/demo/flags/$FLAG/environments/dev/toggle" '{"enabled": false}' | jq -c '{version, enabled: .config.enabled}'
evaluate yash ios

step "Undo: fetch version 2 and save it again, as version 4"
OLD=$(call GET "$API/demo/flags/$FLAG/environments/dev/versions/2" | jq -c .config)
call PUT "$API/demo/flags/$FLAG/environments/dev" "$OLD" -H 'If-Match: "3"' | jq -c '{version, enabled: .config.enabled}'
evaluate yash ios

step "History, newest first"
call GET "$API/demo/flags/$FLAG/audit" | jq -c '.[] | {action, env, fromVersion, toVersion, actor, at}'

step "What an app's SDK downloads (updated right after each save)"
sleep 1
call GET "$SERVER/sdk/v1/projects/demo/environments/dev/flags" \
  | jq -c --arg k "$FLAG" '{seq, flag: (.flags[] | select(.key == $k) | {key, version, configVersion})}'

step "Archive it, so demo runs don't pile up"
call DELETE "$API/demo/flags/$FLAG"
echo "done"
