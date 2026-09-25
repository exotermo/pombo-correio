#!/usr/bin/env bash
# End-to-end proof of the backup/restore procedure against a THROWAWAY Postgres container:
# applies the real Flyway migrations, seeds data, runs backup-postgres.sh, restores with restore-postgres.sh
# into a scratch database, and compares the restored rows with the originals. Touches no real data.
#
#   ./scripts/test-backup-restore.sh          (needs docker; ~30s)
set -euo pipefail
umask 077
here="$(cd "$(dirname "$0")" && pwd)"
# shellcheck source=scripts/lib-backup.sh
. "$here/lib-backup.sh"

container="messager-backup-test-$$"
work="$(mktemp -d)"
trap 'docker rm -f "$container" >/dev/null 2>&1 || true; rm -rf "$work"' EXIT

log "starting throwaway postgres ($container)"
docker run -d --name "$container" -e POSTGRES_PASSWORD=throwaway -e POSTGRES_USER=messaging -e POSTGRES_DB=messaging postgres:17-alpine >/dev/null
for _ in $(seq 1 40); do docker exec "$container" pg_isready -U messaging -d messaging >/dev/null 2>&1 && break; sleep 1; done
sleep 2

psql_in() { docker exec -i "$container" psql -v ON_ERROR_STOP=1 -q -U messaging -d messaging "$@"; }
psql_in -c "CREATE SCHEMA messaging_core"
migrations="$here/../messaging-core/src/main/resources/db/migration"
history="CREATE TABLE messaging_core.messaging_flyway_schema_history (version varchar, success boolean)"
psql_in -c "$history"
for f in $(ls "$migrations"/V*.sql | sort -V); do
  v="$(basename "$f" | sed -E 's/^V([0-9]+)__.*/\1/')"
  { echo "SET search_path TO messaging_core;"; cat "$f"; } | psql_in >/dev/null
  psql_in -c "INSERT INTO messaging_core.messaging_flyway_schema_history VALUES ('$v', true)"
done
log "applied $(ls "$migrations"/V*.sql | wc -l) migrations"

tenant="$(cat /proc/sys/kernel/random/uuid)"
psql_in <<SQL >/dev/null
SET search_path TO messaging_core;
INSERT INTO tenants (id,name,client_id,client_secret_hash,created_at) VALUES ('$tenant','Backup test','client-$tenant','\$2a\$10\$abcdefghijklmnopqrstuv',now());
INSERT INTO audit_events (id,tenant_id,action,resource_type,resource_id,actor_id,details,created_at,result)
  SELECT gen_random_uuid(),'$tenant','TEST_ACTION','TEST',g::text,'tester','row '||g,now(),'SUCCESS' FROM generate_series(1,250) g;
SQL
before="$(psql_in -At -c "SELECT count(*), md5(string_agg(resource_id||details, ',' ORDER BY resource_id)) FROM messaging_core.audit_events")"

export PG_MODE=container POSTGRES_CONTAINER="$container" POSTGRES_USER=messaging POSTGRES_DB=messaging
export BACKUP_DIR="$work/backups"
printf 'correct horse battery staple (test only)' > "$work/pass"; chmod 600 "$work/pass"
export BACKUP_PASSPHRASE_FILE="$work/pass"

"$here/backup-postgres.sh"
backup="$(ls "$BACKUP_DIR"/messager-*.dump.enc | head -1)"
[ -f "$backup.sha256" ] || die "checksum file missing"
grep -q "TEST_ACTION" "$backup" && die "plaintext found inside the encrypted backup" || log "backup is encrypted (no plaintext markers)"

log "restore test into scratch database (kept for comparison)"
"$here/restore-postgres.sh" "$backup" --keep
scratch="$(docker exec "$container" psql -At -U messaging -d postgres -c "SELECT datname FROM pg_database WHERE datname LIKE 'restore_test_%'" | head -1)"
after="$(docker exec "$container" psql -At -U messaging -d "$scratch" -c "SELECT count(*), md5(string_agg(resource_id||details, ',' ORDER BY resource_id)) FROM messaging_core.audit_events")"
[ "$before" = "$after" ] || die "restored data differs: before=[$before] after=[$after]"
log "restored data identical to source ($before)"

# the append-only trigger must have survived the round trip
mutation="$(docker exec "$container" psql -U messaging -d "$scratch" -c "DELETE FROM messaging_core.audit_events" 2>&1 || true)"
if grep -q "append-only" <<<"$mutation"; then log "audit_events still append-only after restore"; else die "audit trail is mutable after restore"; fi

log "negative checks"
cp "$backup" "$work/tampered.dump.enc"; printf 'x' >> "$work/tampered.dump.enc"; cp "$backup.sha256" "$work/tampered.dump.enc.sha256"
if "$here/restore-postgres.sh" "$work/tampered.dump.enc" >/dev/null 2>&1; then die "tampered backup was accepted"; else log "tampered backup rejected"; fi
if BACKUP_PASSPHRASE_FILE=/dev/null "$here/restore-postgres.sh" "$backup" >/dev/null 2>&1; then die "restore worked with a wrong passphrase"; else log "wrong passphrase rejected"; fi
if "$here/restore-postgres.sh" "$backup" --into-production >/dev/null 2>&1; then die "production restore ran without --yes-overwrite"; else log "production restore requires explicit confirmation"; fi

# retention: an old daily backup is pruned, a Sunday one within 8 weeks and a 1st-of-month one are kept
touch "$BACKUP_DIR/messager-20200105T000000Z.dump.enc" "$BACKUP_DIR/messager-20200105T000000Z.dump.enc.sha256"   # old Sunday, beyond weekly window
touch "$BACKUP_DIR/messager-20200110T000000Z.dump.enc"                                                          # old ordinary day
recent_first="$(date -u -d "$(date -u +%Y-%m-01) - 1 month" +%Y%m%d)"
touch "$BACKUP_DIR/messager-${recent_first}T000000Z.dump.enc"
"$here/backup-postgres.sh" >/dev/null 2>&1
[ ! -e "$BACKUP_DIR/messager-20200110T000000Z.dump.enc" ] || die "retention did not prune old backup"
[ ! -e "$BACKUP_DIR/messager-20200105T000000Z.dump.enc" ] || die "retention did not prune old weekly backup"
[ -e "$BACKUP_DIR/messager-${recent_first}T000000Z.dump.enc" ] || die "retention pruned a monthly backup inside the window"
log "retention policy verified"
log "ALL BACKUP/RESTORE CHECKS PASSED"
