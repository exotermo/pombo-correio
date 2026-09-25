#!/usr/bin/env bash
# Restore an encrypted backup produced by backup-postgres.sh.
#
# Default (safe) mode: restore into a scratch database, run sanity checks, drop it. This is the "restore test".
#   ./scripts/restore-postgres.sh backups/messager-20260924T031500Z.dump.enc
#   ./scripts/restore-postgres.sh backups/messager-....dump.enc --keep      # keep the scratch DB to inspect it
# Production restore (DESTRUCTIVE: replaces the contents of $POSTGRES_DB):
#   ./scripts/restore-postgres.sh backups/messager-....dump.enc --into-production --yes-overwrite
#   (stop messaging-core first: docker compose stop messaging-core; start it again afterwards)
#
# Decryption uses BACKUP_PASSPHRASE_FILE (.enc) or BACKUP_AGE_IDENTITY_FILE (.age).
set -euo pipefail
umask 077
# shellcheck source=scripts/lib-backup.sh
. "$(dirname "$0")/lib-backup.sh"

file="${1:-}"; shift || true
[ -n "$file" ] && [ -f "$file" ] || die "usage: $0 <backup file> [--keep] [--into-production --yes-overwrite]"
keep=0; production=0; confirmed=0
for arg in "$@"; do
  case "$arg" in
    --keep) keep=1 ;;
    --into-production) production=1 ;;
    --yes-overwrite) confirmed=1 ;;
    *) die "unknown option $arg" ;;
  esac
done

if [ -f "$file.sha256" ]; then
  [ "$(sha256_of "$file")" = "$(cat "$file.sha256")" ] || die "checksum mismatch: the backup file is corrupted or was modified"
  log "checksum ok"
else
  log "WARNING: no .sha256 next to the backup; skipping integrity pre-check"
fi

psql_admin() { pg_exec psql -v ON_ERROR_STOP=1 -q -U "$POSTGRES_USER" -d postgres "$@"; }

if [ "$production" = 1 ]; then
  [ "$confirmed" = 1 ] || die "--into-production replaces all data in '$POSTGRES_DB'; add --yes-overwrite to confirm"
  db="$POSTGRES_DB"
  log "restoring into PRODUCTION database $db (existing objects are dropped)"
  decrypt_stream "$file" | pg_exec pg_restore --clean --if-exists --no-owner --no-privileges --exit-on-error -U "$POSTGRES_USER" -d "$db"
else
  db="restore_test_$(date -u +%Y%m%d%H%M%S)"
  log "restoring into scratch database $db"
  psql_admin -c "CREATE DATABASE \"$db\"" >/dev/null
  cleanup() { if [ "$keep" = 0 ]; then psql_admin -c "DROP DATABASE IF EXISTS \"$db\"" >/dev/null 2>&1 || true; else log "scratch database kept: $db"; fi; }
  trap cleanup EXIT
  decrypt_stream "$file" | pg_exec pg_restore --no-owner --no-privileges --exit-on-error -U "$POSTGRES_USER" -d "$db"
fi

q() { pg_exec psql -At -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$db" -c "$1"; }
log "sanity checks on $db"
version="$(q "SELECT max(version::int) FROM messaging_core.messaging_flyway_schema_history WHERE success")"
tenants="$(q "SELECT count(*) FROM messaging_core.tenants")"
audits="$(q "SELECT count(*) FROM messaging_core.audit_events")"
users="$(q "SELECT count(*) FROM messaging_core.dashboard_users")"
integrations="$(q "SELECT count(*) FROM messaging_core.integrations")"
plaintext_hashes="$(q "SELECT count(*) FROM messaging_core.integration_credentials WHERE client_secret_hash NOT LIKE '\$2%'")"
trigger="$(q "SELECT count(*) FROM pg_trigger WHERE tgname='audit_events_append_only' AND NOT tgisinternal")"
log "flyway=V$version tenants=$tenants integrations=$integrations dashboard_users=$users audit_events=$audits"
[ -n "$version" ] && [ "$version" -ge 1 ] || die "no successful Flyway migrations found: not a Messager database"
[ "$plaintext_hashes" = 0 ] || die "found integration secrets that are not BCrypt hashes"
if [ "$version" -ge 11 ]; then [ "$trigger" = 1 ] || die "audit_events append-only trigger is missing after restore"; fi
log "restore verified OK"
[ "$production" = 1 ] && log "start messaging-core again (docker compose start messaging-core) and check /actuator/health" || true
