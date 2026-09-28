#!/usr/bin/env bash
# End-to-end smoke test of the real container stack (built from source) under a throwaway compose project:
# migrations, health, dashboard human auth with TOTP, integrations, OAuth, webhooks, metrics, and "no secrets in logs".
#   ./scripts/smoke-test.sh            (needs docker, curl, python3; ~3-6 min on first build)
#   KEEP=1 ./scripts/smoke-test.sh     leave the stack running for inspection
set -euo pipefail
cd "$(dirname "$0")/.."

project="messager-smoke-$$"
port="${SMOKE_CORE_PORT:-18090}"
mailport="${SMOKE_MAIL_PORT:-18025}"
base="http://127.0.0.1:$port"
work="$(mktemp -d)"
rand() { python3 - "$1" <<'PY'
import base64, os, sys
print(base64.urlsafe_b64encode(os.urandom(int(sys.argv[1]))).decode().rstrip("="))
PY
}
b64key() { head -c 32 /dev/urandom | base64; }

cat > "$work/env" <<ENV
POSTGRES_PASSWORD=$(rand 24)
MESSAGING_JWT_SECRET=$(rand 48)
MESSAGING_ADMIN_TOKEN=$(rand 32)
SIDECAR_INTERNAL_TOKEN=$(rand 32)
MESSAGING_CHANNEL_CREDENTIAL_KEY=$(b64key)
MESSAGING_DASHBOARD_MFA_KEY=$(b64key)
MESSAGING_METRICS_TOKEN=$(rand 32)
MESSAGING_DASHBOARD_MAIL_FROM=smoke@messager.local
MESSAGING_DASHBOARD_PUBLIC_URL=http://127.0.0.1:5175
MESSAGING_SMTP_HOST=mailpit
MESSAGING_SMTP_PORT=1025
MESSAGING_SMTP_AUTH=false
MESSAGING_SMTP_STARTTLS=false
MESSAGING_CORE_PORT=$port
MAILPIT_PORT=$mailport
ENV
set -a; . "$work/env"; set +a
compose() { docker compose --project-name "$project" --env-file "$work/env" "$@"; }

cleanup() {
  if [ "${KEEP:-0}" = 1 ]; then echo "KEEP=1: stack left running as project $project (env in $work)"; return; fi
  docker rm -f "$project-receiver" >/dev/null 2>&1 || true
  compose down -v --remove-orphans >/dev/null 2>&1 || true
  rm -rf "$work"
}
trap cleanup EXIT
fail() { echo "SMOKE FAIL: $*" >&2; compose logs --no-color --tail 60 messaging-core >&2 || true; exit 1; }
ok() { echo "  ✓ $*"; }
jget() { python3 -c 'import json,sys; d=json.load(sys.stdin)
for k in sys.argv[1].split("."):
    d = d[int(k)] if k.isdigit() else d[k]
print(d if not isinstance(d,(dict,list)) else json.dumps(d))' "$1"; }
code() { curl -s -o /dev/null -w '%{http_code}' "$@"; }
totp() { python3 - "$1" <<'PY'
import base64, hashlib, hmac, struct, sys, time
secret = base64.b32decode(sys.argv[1].upper() + "=" * (-len(sys.argv[1]) % 8))
counter = int(time.time()) // 30
digest = hmac.new(secret, struct.pack(">Q", counter), hashlib.sha1).digest()
offset = digest[-1] & 0x0F
print("%06d" % ((struct.unpack(">I", digest[offset:offset + 4])[0] & 0x7FFFFFFF) % 1_000_000))
PY
}

echo "== building and starting the stack ($project)"
compose up -d --build postgres redis mailpit whatsapp-sidecar messaging-core

echo "== waiting for readiness"
for i in $(seq 1 90); do
  [ "$(code "$base/actuator/health/readiness")" = 200 ] && break
  [ "$i" = 90 ] && fail "core did not become ready"
  sleep 3
done
ok "readiness UP"
[ "$(curl -s "$base/actuator/health" | jget status)" = UP ] || fail "overall health is not UP"
[ "$(curl -s "$base/actuator/health" | python3 -c 'import json,sys; print("components" in json.load(sys.stdin))')" = False ] || fail "public health leaks components"
ok "public health is status-only"
[ "$(code "$base/actuator/prometheus")" = 401 ] || fail "prometheus must require the scrape token"
metrics="$(curl -s -H "Authorization: Bearer $MESSAGING_METRICS_TOKEN" "$base/actuator/prometheus")"
# (captured first: `grep -q` closing the pipe early would make curl fail under pipefail)
grep -q '^http_requests_total' <<<"$metrics" || fail "metrics not exposed to the scraper"
for family in oauth_token_issued_total webhook_deliveries_total messages_received_total rate_limit_rejections_total webhook_queue_depth; do grep -q "^$family" <<<"$metrics" || fail "metric $family missing"; done
ok "prometheus protected and serving"
req_id="$(python3 -c 'import uuid; print(uuid.uuid4())')"
[ "$(curl -s -D - -o /dev/null -H "X-Request-Id: $req_id" "$base/api/v1/channels" | tr -d '\r' | awk -F': ' 'tolower($1)=="x-request-id"{print $2}')" = "$req_id" ] || fail "X-Request-Id not propagated"
ok "X-Request-Id propagated on a 401"

echo "== tenant + dashboard owner (invite -> activate -> TOTP -> login)"
tenant="$(curl -s -X POST "$base/api/v1/admin/tenants" -H "X-Admin-Token: $MESSAGING_ADMIN_TOKEN" -H 'Content-Type: application/json' -d '{"name":"Smoke Inc"}')"
tenant_id="$(echo "$tenant" | jget tenantId)"
[ "$(code -X POST "$base/api/v1/admin/dashboard-invitations" -H "X-Admin-Token: $MESSAGING_ADMIN_TOKEN" -H 'Content-Type: application/json' -d "{\"tenantId\":\"$tenant_id\",\"email\":\"owner@smoke.test\"}")" = 202 ] || fail "invitation not accepted"
sleep 2
mail_id="$(curl -s "http://127.0.0.1:$mailport/api/v1/messages" | jget messages.0.ID)"
token="$(curl -s "http://127.0.0.1:$mailport/api/v1/message/$mail_id" | python3 -c 'import json,re,sys; print(re.search(r"token=([A-Za-z0-9_-]+)", json.load(sys.stdin)["Text"]).group(1))')"
password="smoke-owner-password-123"
[ "$(code -X POST "$base/api/v1/dashboard-auth/activate" -H 'Content-Type: application/json' -d "{\"token\":\"$token\",\"password\":\"$password\"}")" = 204 ] || fail "activation failed"
challenge="$(curl -s -X POST "$base/api/v1/dashboard-auth/login" -H 'Content-Type: application/json' -d "{\"email\":\"owner@smoke.test\",\"password\":\"$password\"}" | jget challenge)"
secret="$(curl -s -X POST "$base/api/v1/dashboard-auth/mfa/setup" -H 'Content-Type: application/json' -d "{\"challenge\":\"$challenge\"}" | jget secret)"
session="$(curl -s -X POST "$base/api/v1/dashboard-auth/mfa/confirm" -H 'Content-Type: application/json' -d "{\"challenge\":\"$challenge\",\"code\":\"$(totp "$secret")\"}")"
owner="$(echo "$session" | jget accessToken)"
[ "$(curl -s "$base/api/v1/dashboard-auth/me" -H "Authorization: Bearer $owner" | jget role)" = OWNER ] || fail "bootstrap user is not OWNER"
ok "owner signed in with password + TOTP (role OWNER)"
sessions="$(curl -s "$base/api/v1/dashboard-users/sessions" -H "Authorization: Bearer $owner")"
[ "$(echo "$sessions" | jget 0.current)" = True ] || fail "session not listed"
ok "server-side session listed"

echo "== integration (AI-agent preset), OAuth, heartbeat"
created="$(curl -s -X POST "$base/api/v1/integrations" -H "Authorization: Bearer $owner" -H 'Content-Type: application/json' -d '{"slug":"agente","name":"Agente","integrationType":"AI_AGENT","preset":"AI_AGENT"}')"
client_id="$(echo "$created" | jget clientId)"; client_secret="$(echo "$created" | jget clientSecret)"; integration_id="$(echo "$created" | jget integration.id)"
tok="$(curl -s -u "$client_id:$client_secret" -d grant_type=client_credentials "$base/oauth/token" | jget access_token)"
[ "$(curl -s "$base/api/v1/integrations/me" -H "Authorization: Bearer $tok" | jget slug)" = agente ] || fail "/integrations/me"
[ "$(code -X POST "$base/api/v1/integrations/heartbeat" -H "Authorization: Bearer $tok")" = 200 ] || fail "heartbeat"
[ "$(code "$base/api/v1/audit-events" -H "Authorization: Bearer $tok")" = 403 ] || fail "integration must not read the audit trail"
ok "token issued, /me and heartbeat work, admin surface denied"
[ "$(code -X POST "$base/api/v1/integrations/$integration_id/disable" -H "Authorization: Bearer $owner")" = 200 ] || fail "disable"
[ "$(code -u "$client_id:$client_secret" -d grant_type=client_credentials "$base/oauth/token")" = 401 ] || fail "disabled integration issued a token"
curl -s -o /dev/null -X POST "$base/api/v1/integrations/$integration_id/enable" -H "Authorization: Bearer $owner"
rotated="$(curl -s -X POST "$base/api/v1/integrations/$integration_id/rotate-secret" -H "Authorization: Bearer $owner" | jget clientSecret)"
[ "$(code -u "$client_id:$client_secret" -d grant_type=client_credentials "$base/oauth/token")" = 401 ] || fail "old secret still works after rotation"
[ "$(code -u "$client_id:$rotated" -d grant_type=client_credentials "$base/oauth/token")" = 200 ] || fail "new secret rejected"
ok "disable blocks tokens; rotation invalidates the old secret"

echo "== webhook delivery to a receiver on the compose network"
cat > "$work/receiver.conf" <<'NGINX'
server { listen 80; location / { access_log /dev/stdout; return 200 "ok\n"; } }
NGINX
docker run -d --name "$project-receiver" --network "${project}_messaging_internal" --network-alias smoke-receiver -v "$work/receiver.conf:/etc/nginx/conf.d/default.conf:ro" nginx:1.27-alpine >/dev/null
cb="$(curl -s -X POST "$base/api/v1/callbacks" -H "Authorization: Bearer $owner" -H 'Content-Type: application/json' -d '{"url":"http://smoke-receiver/hook","contractVersion":2}')"
cb_id="$(echo "$cb" | jget id)"
curl -s -o /dev/null -X POST "$base/api/v1/callbacks/$cb_id/test" -H "Authorization: Bearer $owner"
for i in $(seq 1 20); do
  st="$(curl -s "$base/api/v1/callbacks/$cb_id/deliveries" -H "Authorization: Bearer $owner" | jget 0.status 2>/dev/null || echo none)"
  [ "$st" = DONE ] && break; sleep 2
done
[ "$st" = DONE ] || fail "webhook test delivery did not complete (status $st)"
receiver_log="$(docker logs "$project-receiver" 2>&1)"
grep -q 'POST /hook' <<<"$receiver_log" || fail "receiver never saw the POST"
ok "signed webhook delivered and recorded"

echo "== rate limiter backend"
redis_keys="$(compose exec -T redis redis-cli --scan --pattern 'messager:rl:*' | head -3)"
[ -n "$redis_keys" ] || fail "rate limit counters are not in Redis (limiter fell back to memory?)"
ok "rate limit counters live in Redis (shared across instances)"

echo "== hardening checks"
[ "$(compose exec -T messaging-core id -u | tr -d '\r')" != 0 ] || fail "core container runs as root"
ok "core runs as non-root"
logs="$(compose logs --no-color messaging-core 2>&1)"
for leak in "$client_secret" "$rotated" "$password" "$tok" "$owner" "$(echo "$cb" | jget secret)"; do
  if grep -qF -- "$leak" <<<"$logs"; then fail "a secret or token appears in the container logs"; fi
done
grep -q '"request_id"' <<<"$logs" || fail "logs are not structured JSON"
ok "no secret/token in logs; JSON structured logs with request_id"
if docker exec "$(compose ps -q postgres)" psql -U messaging -d messaging -Atc "select count(*) from messaging_core.audit_events where details like '%$client_secret%' or details like '%$rotated%'" | grep -qv '^0$'; then fail "secret found in audit trail"; fi
[ "$(docker exec "$(compose ps -q postgres)" psql -U messaging -d messaging -Atc "select count(*) from messaging_core.integration_credentials where client_secret_hash not like '\$2%'")" = 0 ] || fail "integration secret stored without BCrypt"
[ "$(docker exec "$(compose ps -q postgres)" psql -U messaging -d messaging -Atc "select count(*) from messaging_core.callback_subscriptions where secret is not null")" = 0 ] || fail "webhook secret stored in plaintext"
ok "secrets only stored hashed/encrypted"
echo "ALL SMOKE CHECKS PASSED"
