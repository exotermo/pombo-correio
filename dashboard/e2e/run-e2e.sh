#!/usr/bin/env bash
# Boots the real backend stack (messager-interface smoke stack, built from source) + this SPA (vite dev server on :5173, an allowed CORS origin)
# and drives it with Chromium: activation/TOTP login, integrations, webhooks, audit filters/export, users, sessions, API docs, axe a11y, keyboard, mobile.
#   MESSAGER_INTERFACE=~/projects/messager-interface ./e2e/run-e2e.sh
set -euo pipefail
cd "$(dirname "$0")/.."
backend="${MESSAGER_INTERFACE:-$HOME/projects/messager-interface}"
tools="$(mktemp -d)"
log="$(mktemp)"
cleanup() {
  [ -n "${vite_pid:-}" ] && kill "$vite_pid" 2>/dev/null || true
  if [ -n "${project:-}" ]; then
    docker rm -f "$project-receiver" >/dev/null 2>&1 || true
    docker compose --project-name "$project" --env-file "$envfile" -f "$backend/docker-compose.yml" down -v --remove-orphans >/dev/null 2>&1 || true
  fi
  rm -rf "$tools" "$log"
}
trap cleanup EXIT

echo "== starting backend stack"
(cd "$backend" && KEEP=1 ./scripts/smoke-test.sh) | tee "$log" | tail -3
project="$(sed -n 's/^KEEP=1: stack left running as project \([^ ]*\) (env in \(.*\))$/\1/p' "$log")"
workdir="$(sed -n 's/^KEEP=1: stack left running as project \([^ ]*\) (env in \(.*\))$/\2/p' "$log")"
envfile="$workdir/env"
admin="$(grep '^MESSAGING_ADMIN_TOKEN=' "$envfile" | cut -d= -f2)"

echo "== starting the SPA"
VITE_MESSAGING_CORE_URL=http://127.0.0.1:18090 npx vite --port 5173 --strictPort --host 127.0.0.1 >/dev/null 2>&1 &
vite_pid=$!
for _ in $(seq 1 30); do curl -fs http://127.0.0.1:5173/ >/dev/null && break; sleep 1; done

echo "== installing browser tooling (temporary)"
(cd "$tools" && npm init -y >/dev/null && npm i playwright @axe-core/playwright >/dev/null 2>&1 && npx playwright install chromium >/dev/null 2>&1)
repo="$PWD"; mkdir -p "$repo/e2e/screenshots"
cp e2e/e2e.mjs "$tools/e2e.mjs"   # ESM resolves packages relative to the script, so run it from the tools dir
(cd "$tools" && ADMIN_TOKEN="$admin" OUT="$repo/e2e/screenshots" node e2e.mjs)
