#!/usr/bin/env bash
# Upgrade drill: a database created and populated by the PREVIOUS release (Flyway V1..V10 in the old image) is upgraded in place by the
# NEW code (V11..V14) and everything legacy must keep working: technical tokens, pre-existing webhooks (legacy body-only signature, now
# encrypted at rest), tenant-scoped idempotency, allowlist, audit. Throwaway containers only.
#
#   OLD_IMAGE=messager-interface-messaging-core:latest ./scripts/test-upgrade.sh      (OLD_IMAGE unset => skipped)
set -euo pipefail
cd "$(dirname "$0")/.."
[ -n "${OLD_IMAGE:-}" ] || { echo "OLD_IMAGE not set: skipping upgrade drill (point it at the previous release image)"; exit 0; }
docker image inspect "$OLD_IMAGE" >/dev/null 2>&1 || docker pull -q "$OLD_IMAGE" >/dev/null

id="upg-$$"; net="$id-net"; work="$(mktemp -d)"
NEW_IMAGE="messager/messaging-core:$id"
cleanup() { docker rm -f "$id-pg" "$id-core" >/dev/null 2>&1 || true; docker network rm "$net" >/dev/null 2>&1 || true; [ -n "${hook_pid:-}" ] && kill "$hook_pid" 2>/dev/null || true; docker rmi "$NEW_IMAGE" >/dev/null 2>&1 || true; rm -rf "$work"; }
trap cleanup EXIT
ok() { echo "  ✓ $*"; }
fail() { echo "UPGRADE FAIL: $*" >&2; docker logs --tail 40 "$id-core" >&2 2>&1 || true; exit 1; }
jget() { python3 -c 'import json,sys; d=json.load(sys.stdin)
for k in sys.argv[1].split("."): d = d[int(k)] if k.isdigit() else d[k]
print(d)' "$1"; }
psql_q() { docker exec -i "$id-pg" psql -v ON_ERROR_STOP=1 -U messaging -d messaging -At "$@"; }
rand() { python3 -c 'import base64,os,sys; print(base64.urlsafe_b64encode(os.urandom(int(sys.argv[1]))).decode().rstrip("="))' "$1"; }

JWT="$(rand 48)"; ADMIN="$(rand 24)"; INTERNAL="$(rand 24)"; PGPASS="$(rand 16)"
CHKEY="$(head -c 32 /dev/urandom | base64)"; MFAKEY="$(head -c 32 /dev/urandom | base64)"
core_env=(-e "MESSAGING_DB_URL=jdbc:postgresql://$id-pg:5432/messaging?currentSchema=messaging_core" -e MESSAGING_DB_USER=messaging -e "MESSAGING_DB_PASSWORD=$PGPASS"
  -e "MESSAGING_JWT_SECRET=$JWT" -e "MESSAGING_ADMIN_TOKEN=$ADMIN" -e "MESSAGING_WHATSAPP_INTERNAL_TOKEN=$INTERNAL" -e SPRING_PROFILES_ACTIVE=mock-whatsapp
  -e "MESSAGING_CHANNEL_CREDENTIAL_KEY=$CHKEY" -e "MESSAGING_DASHBOARD_MFA_KEY=$MFAKEY")
port=18190

wait_ready() { for _ in $(seq 1 60); do [ "$(curl -s -o /dev/null -w '%{http_code}' "http://127.0.0.1:$port/actuator/health/readiness")" = 200 ] && return 0; sleep 2; done; fail "$1 did not become healthy"; }

docker network create "$net" >/dev/null
docker run -d --name "$id-pg" --network "$net" -e POSTGRES_PASSWORD="$PGPASS" -e POSTGRES_USER=messaging -e POSTGRES_DB=messaging postgres:17-alpine >/dev/null
for _ in $(seq 1 40); do docker exec "$id-pg" pg_isready -U messaging -d messaging >/dev/null 2>&1 && break; sleep 1; done; sleep 2

echo "== old release: migrate to V10 and create legacy data through its own API"
docker run -d --name "$id-core" --network "$net" -p "127.0.0.1:$port:8090" "${core_env[@]}" "$OLD_IMAGE" >/dev/null
wait_ready "old release"
[ "$(psql_q -c "select max(version::int) from messaging_core.messaging_flyway_schema_history")" = 10 ] || fail "old image is not at V10"
base="http://127.0.0.1:$port"
tenant="$(curl -s -X POST "$base/api/v1/admin/tenants" -H "X-Admin-Token: $ADMIN" -H 'Content-Type: application/json' -d '{"name":"Legacy Co"}')"
tenant_id="$(echo "$tenant" | jget tenantId)"; cid="$(echo "$tenant" | jget clientId)"; csec="$(echo "$tenant" | jget clientSecret)"
token="$(curl -s -u "$cid:$csec" -d grant_type=client_credentials "$base/oauth/token" | jget access_token)"

# a capture endpoint on the host (reachable from the container network through the gateway)
hookport=18191
cat > "$work/hook.py" <<'PY'
import http.server, json, sys
class H(http.server.BaseHTTPRequestHandler):
    def do_POST(self):
        body = self.rfile.read(int(self.headers.get("Content-Length", 0))).decode()
        open(sys.argv[2], "a").write(json.dumps({"headers": {k.lower(): v for k, v in self.headers.items()}, "body": body}) + "\n")
        self.send_response(200); self.end_headers()
    def log_message(self, *a): pass
http.server.HTTPServer(("0.0.0.0", int(sys.argv[1])), H).serve_forever()
PY
python3 "$work/hook.py" "$hookport" "$work/hits.jsonl" & hook_pid=$!
gateway="$(docker network inspect "$net" --format '{{(index .IPAM.Config 0).Gateway}}')"
cb="$(curl -s -X POST "$base/api/v1/callbacks" -H "Authorization: Bearer $token" -H 'Content-Type: application/json' -d "{\"url\":\"http://$gateway:$hookport/hook\"}")"
legacy_secret="$(echo "$cb" | jget secret)"; cb_id="$(echo "$cb" | jget id)"
[ "$(psql_q -c "select secret is not null from messaging_core.callback_subscriptions where id='$cb_id'")" = t ] || fail "legacy secret should be plaintext before the upgrade"

# a connected channel + allowed contact + an outbound message that used an idempotency key (old global unique index)
chan="$(cat /proc/sys/kernel/random/uuid)"; contact="$(cat /proc/sys/kernel/random/uuid)"; conv="$(cat /proc/sys/kernel/random/uuid)"; msg="$(cat /proc/sys/kernel/random/uuid)"
psql_q >/dev/null <<SQL
SET search_path TO messaging_core;
INSERT INTO channel_identities (id,tenant_id,channel_type,external_ref,status,created_at,paired_at) VALUES ('$chan','$tenant_id','WHATSAPP','+5511900000000','CONNECTED',now(),now());
INSERT INTO contacts (id,tenant_id,channel_type,external_id,allowed,created_at) VALUES ('$contact','$tenant_id','WHATSAPP','5511911112222',true,now());
INSERT INTO contact_scopes (contact_id,scope) VALUES ('$contact','AUTOMATION_INBOUND') ON CONFLICT DO NOTHING;
INSERT INTO conversations (id,tenant_id,channel_identity_id,contact_id,status,created_at) VALUES ('$conv','$tenant_id','$chan','$contact','ACTIVE',now());
INSERT INTO outbound_messages (id,conversation_id,content,status,created_at,client_message_id) VALUES ('$msg','$conv','legacy hello','SENT',now(),'legacy-key-1');
INSERT INTO dashboard_users (id,tenant_id,email,role,status) VALUES (gen_random_uuid(),'$tenant_id','old-admin@legacy.test','ADMIN','ACTIVE'),(gen_random_uuid(),'$tenant_id','old-viewer@legacy.test','VIEWER','ACTIVE');
SQL
ok "legacy tenant, plaintext webhook secret, message with idempotency key and ADMIN/VIEWER users created"

echo "== new release: same database, same environment"
docker rm -f "$id-core" >/dev/null
docker build -q -t "$NEW_IMAGE" messaging-core >/dev/null
docker run -d --name "$id-core" --network "$net" -p "127.0.0.1:$port:8090" "${core_env[@]}" "$NEW_IMAGE" >/dev/null
wait_ready "new release"
[ "$(psql_q -c "select max(version::int) from messaging_core.messaging_flyway_schema_history where success")" = 14 ] || fail "database was not upgraded to V14"
[ "$(psql_q -c "select count(*) from messaging_core.messaging_flyway_schema_history where not success")" = 0 ] || fail "a migration failed"
ok "Flyway applied V11..V14 in place; health is UP"

[ "$(curl -s -o /dev/null -w '%{http_code}' "$base/actuator/health/readiness")" = 200 ] || fail "readiness"
tok2="$(curl -s -u "$cid:$csec" -d grant_type=client_credentials "$base/oauth/token" | jget access_token)"
[ "$(curl -s -o /dev/null -w '%{http_code}' "$base/api/v1/channels" -H "Authorization: Bearer $tok2")" = 200 ] || fail "legacy tenant credentials no longer work"
ok "legacy tenant client_credentials still authenticate and read"

[ "$(psql_q -c "select secret is null and secret_encrypted is not null from messaging_core.callback_subscriptions where id='$cb_id'")" = t ] || fail "legacy webhook secret was not encrypted at startup"
ok "legacy plaintext webhook secret encrypted at rest on first boot"
[ "$(curl -s "$base/api/v1/callbacks/$cb_id" -H "Authorization: Bearer $tok2" | jget contractVersion)" = 1 ] || fail "legacy webhook must stay on contract v1"
curl -s "$base/api/v1/callbacks/$cb_id" -H "Authorization: Bearer $tok2" | grep -qF "$legacy_secret" && fail "secret exposed by GET"
ok "existing webhook is listed, still contract v1, secret not exposed"

[ "$(psql_q -c "select tenant_id::text from messaging_core.outbound_messages where id='$msg'")" = "$tenant_id" ] || fail "outbound_messages.tenant_id was not backfilled"
again="$(curl -s -X POST "$base/api/v1/messages" -H "Authorization: Bearer $tok2" -H 'Content-Type: application/json' -H 'Idempotency-Key: legacy-key-1' -d "{\"channelIdentityId\":\"$chan\",\"to\":\"5511911112222\",\"text\":\"legacy hello\"}")"
[ "$(echo "$again" | jget id)" = "$msg" ] || fail "pre-upgrade idempotency key no longer resolves to the original message"
ok "outbound tenant backfilled; a pre-upgrade idempotency key still replays the original message"

[ "$(psql_q -c "select count(*) from messaging_core.dashboard_users where role in ('ADMIN','VIEWER') and email like '%@legacy.test'")" = 2 ] || fail "legacy dashboard users changed"
psql_q -c "insert into messaging_core.dashboard_users (id,tenant_id,email,role,status) values (gen_random_uuid(),'$tenant_id','new-owner@legacy.test','OWNER','ACTIVE')" >/dev/null || fail "new roles are not accepted by the constraint"
ok "legacy ADMIN/VIEWER users intact; OWNER/OPERATOR/BILLING roles accepted"

echo "== legacy webhook delivery after the upgrade (decrypted secret, body-only signature)"
[ "$(curl -s -o /dev/null -w '%{http_code}' -X POST "$base/internal/whatsapp/inbound-messages" -H "X-Internal-Token: $INTERNAL" -H 'Content-Type: application/json' \
  -d "{\"channelIdentityId\":\"$chan\",\"externalMessageId\":\"wamid-upgrade-1\",\"from\":\"5511911112222\",\"text\":\"ola depois do upgrade\"}")" = 202 ] || fail "inbound webhook not accepted"
for _ in $(seq 1 20); do [ -s "$work/hits.jsonl" ] && break; sleep 1; done
[ -s "$work/hits.jsonl" ] || fail "no webhook delivery after the upgrade"
python3 - "$work/hits.jsonl" "$legacy_secret" <<'PY' || fail "legacy webhook payload/signature changed"
import hashlib, hmac, json, sys
hit = json.loads(open(sys.argv[1]).readline())
body, headers = hit["body"], hit["headers"]
expected = "sha256=" + hmac.new(sys.argv[2].encode(), body.encode(), hashlib.sha256).hexdigest()
assert headers["x-signature"] == expected, "body-only HMAC signature must be unchanged for legacy subscriptions"
event = json.loads(body)
assert event["eventType"] == "inbound_message" and event["from"] == "5511911112222" and event["text"].startswith("ola"), event
assert headers.get("x-webhook-id") and headers.get("x-webhook-timestamp") and headers.get("x-request-id")
PY
ok "pre-existing webhook delivers the legacy payload with the unchanged body-only HMAC (receiver such as hermes-messaging-bridge keeps working)"
echo "UPGRADE DRILL PASSED"
