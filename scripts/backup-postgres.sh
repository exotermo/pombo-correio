#!/usr/bin/env bash
# Encrypted logical backup of the messaging database with GFS retention.
#
#   BACKUP_DIR=/var/backups/messager BACKUP_PASSPHRASE_FILE=/etc/messager/backup.pass ./scripts/backup-postgres.sh
#
# Environment:
#   BACKUP_DIR                 destination directory (default ./backups, created with mode 700)
#   BACKUP_PASSPHRASE_FILE     file holding the encryption passphrase (openssl AES-256, PBKDF2 600k)   } one of these two
#   BACKUP_AGE_RECIPIENT       age public key (recommended: the private key never has to live on this host) }
#   RETENTION_DAILY_DAYS       keep every backup for N days (default 14)
#   RETENTION_WEEKLY_WEEKS     additionally keep the Sunday backup for N weeks (default 8)
#   RETENTION_MONTHLY_MONTHS   additionally keep the 1st-of-month backup for N months (default 12)
#   PG_MODE / POSTGRES_*       see scripts/lib-backup.sh
# Output: messager-<UTC timestamp>.dump.{enc|age} plus a .sha256 of the ciphertext.
set -euo pipefail
umask 077
# shellcheck source=scripts/lib-backup.sh
. "$(dirname "$0")/lib-backup.sh"

BACKUP_DIR="${BACKUP_DIR:-./backups}"
RETENTION_DAILY_DAYS="${RETENTION_DAILY_DAYS:-14}"
RETENTION_WEEKLY_WEEKS="${RETENTION_WEEKLY_WEEKS:-8}"
RETENTION_MONTHLY_MONTHS="${RETENTION_MONTHLY_MONTHS:-12}"

mkdir -p "$BACKUP_DIR"; chmod 700 "$BACKUP_DIR"
exec 9>"$BACKUP_DIR/.backup.lock"
flock -n 9 || die "another backup is already running"

stamp="$(date -u +%Y%m%dT%H%M%SZ)"
suffix="$(encryption_suffix)"
target="$BACKUP_DIR/messager-$stamp.dump.$suffix"
partial="$target.partial"
trap 'rm -f "$partial"' EXIT

log "dumping database $POSTGRES_DB (custom format, no ownership) -> $(basename "$target")"
# Custom format is compressed and lets restore pick objects; the dump never touches disk unencrypted.
pg_exec pg_dump --format=custom --no-owner --no-privileges -U "$POSTGRES_USER" -d "$POSTGRES_DB" | encrypt_stream > "$partial"
[ -s "$partial" ] || die "backup produced an empty file"

# Prove the archive is decryptable and structurally valid before it replaces anything (catches wrong key / truncation).
log "verifying archive"
mv "$partial" "$target"
entries="$(decrypt_stream "$target" | pg_exec pg_restore --list | grep -c . || true)"
[ "${entries:-0}" -gt 10 ] || { rm -f "$target"; die "archive failed verification (only ${entries:-0} catalogue entries)"; }
sha256_of "$target" > "$target.sha256"
chmod 600 "$target" "$target.sha256"
log "backup complete: $(basename "$target") ($(du -h "$target" | cut -f1), $entries catalogue entries, sha256 $(cut -c1-16 "$target.sha256")…)"

# --- GFS retention -----------------------------------------------------------------------------------------
now_epoch="$(date -u +%s)"
for file in "$BACKUP_DIR"/messager-*.dump.*; do
  case "$file" in *.sha256|*.partial) continue ;; esac
  base="$(basename "$file")"
  ts="${base#messager-}"; ts="${ts%%.*}"                  # 20260924T031500Z
  day="${ts:0:8}"
  file_epoch="$(date -u -d "${day:0:4}-${day:4:2}-${day:6:2}" +%s 2>/dev/null)" || continue
  age_days=$(( (now_epoch - file_epoch) / 86400 ))
  keep=0
  [ "$age_days" -le "$RETENTION_DAILY_DAYS" ] && keep=1
  if [ "$(date -u -d "${day:0:4}-${day:4:2}-${day:6:2}" +%u)" = "7" ] && [ "$age_days" -le $(( RETENTION_WEEKLY_WEEKS * 7 )) ]; then keep=1; fi
  if [ "${day:6:2}" = "01" ] && [ "$age_days" -le $(( RETENTION_MONTHLY_MONTHS * 31 )) ]; then keep=1; fi
  if [ "$keep" = 0 ]; then log "retention: removing $base"; rm -f "$file" "$file.sha256"; fi
done
log "done"
