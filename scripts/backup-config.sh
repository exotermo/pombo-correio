#!/usr/bin/env bash
# Encrypted backup of the deployment configuration: .env (contains the AES keys and every secret),
# docker-compose.yml, nginx/other config. Keep this archive OFF the host and separate from database backups:
# the database dump is useless without MESSAGING_CHANNEL_CREDENTIAL_KEY and MESSAGING_DASHBOARD_MFA_KEY.
#
#   BACKUP_DIR=... BACKUP_PASSPHRASE_FILE=... ./scripts/backup-config.sh [extra-file ...]
set -euo pipefail
umask 077
# shellcheck source=scripts/lib-backup.sh
. "$(dirname "$0")/lib-backup.sh"

BACKUP_DIR="${BACKUP_DIR:-./backups}"
mkdir -p "$BACKUP_DIR"; chmod 700 "$BACKUP_DIR"
cd "$COMPOSE_DIR"
files=()
for candidate in .env docker-compose.yml compose.yaml compose.override.yml .env.example "$@"; do [ -f "$candidate" ] && files+=("$candidate"); done
[ "${#files[@]}" -gt 0 ] || die "nothing to back up in $COMPOSE_DIR"
case " ${files[*]} " in *" .env "*) ;; *) log "WARNING: no .env found: the AES keys are NOT part of this archive" ;; esac

stamp="$(date -u +%Y%m%dT%H%M%SZ)"
target="$BACKUP_DIR/messager-config-$stamp.tar.$(encryption_suffix)"
tar -cf - "${files[@]}" | encrypt_stream > "$target"
[ -s "$target" ] || die "config backup is empty"
sha256_of "$target" > "$target.sha256"
chmod 600 "$target" "$target.sha256"
log "config backup written: $(basename "$target") (${#files[@]} files). Store it in a different location than the database dumps."
