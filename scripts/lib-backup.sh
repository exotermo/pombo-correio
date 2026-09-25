#!/usr/bin/env bash
# Shared helpers for backup/restore scripts. Sourced, not executed.
# Never echoes secrets: passphrases come from files, database passwords from the container/environment.

log() { printf '%s %s\n' "$(date -u +%FT%TZ)" "$*" >&2; }
die() { log "ERROR: $*"; exit 1; }

# PG_MODE=compose (default): run pg tools inside the compose postgres service.
# PG_MODE=container: run inside the container named by POSTGRES_CONTAINER.
# PG_MODE=direct: use pg_dump/pg_restore/psql from PATH with the standard PG* environment variables.
PG_MODE="${PG_MODE:-compose}"
POSTGRES_DB="${POSTGRES_DB:-messaging}"
POSTGRES_USER="${POSTGRES_USER:-messaging}"
COMPOSE_DIR="${COMPOSE_DIR:-$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)}"

pg_exec() {
  # usage: pg_exec <command> [args...]   (stdin/stdout are passed through)
  case "$PG_MODE" in
    compose)   (cd "$COMPOSE_DIR" && docker compose exec -T postgres "$@") ;;
    container) [ -n "${POSTGRES_CONTAINER:-}" ] || die "POSTGRES_CONTAINER is required for PG_MODE=container"
               docker exec -i "$POSTGRES_CONTAINER" "$@" ;;
    direct)    "$@" ;;
    *)         die "unknown PG_MODE=$PG_MODE" ;;
  esac
}

encrypt_stream() {
  if [ -n "${BACKUP_AGE_RECIPIENT:-}" ] && command -v age >/dev/null 2>&1; then
    age -r "$BACKUP_AGE_RECIPIENT"
  else
    [ -n "${BACKUP_PASSPHRASE_FILE:-}" ] && [ -r "$BACKUP_PASSPHRASE_FILE" ] || die "set BACKUP_AGE_RECIPIENT (+age) or BACKUP_PASSPHRASE_FILE (readable file, chmod 600)"
    openssl enc -aes-256-cbc -pbkdf2 -iter 600000 -salt -pass "file:$BACKUP_PASSPHRASE_FILE"
  fi
}

decrypt_stream() {
  # The encryption scheme is recorded in the file name suffix: .age or .enc
  case "$1" in
    *.age) [ -n "${BACKUP_AGE_IDENTITY_FILE:-}" ] || die "BACKUP_AGE_IDENTITY_FILE is required to decrypt .age backups"
           age -d -i "$BACKUP_AGE_IDENTITY_FILE" < "$1" ;;
    *.enc) [ -n "${BACKUP_PASSPHRASE_FILE:-}" ] && [ -r "$BACKUP_PASSPHRASE_FILE" ] || die "BACKUP_PASSPHRASE_FILE is required to decrypt .enc backups"
           openssl enc -d -aes-256-cbc -pbkdf2 -iter 600000 -pass "file:$BACKUP_PASSPHRASE_FILE" < "$1" ;;
    *)     die "unrecognised backup suffix (expected .age or .enc): $1" ;;
  esac
}

encryption_suffix() {
  if [ -n "${BACKUP_AGE_RECIPIENT:-}" ] && command -v age >/dev/null 2>&1; then echo age; else echo enc; fi
}

sha256_of() { sha256sum "$1" | awk '{print $1}'; }
