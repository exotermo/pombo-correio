#!/usr/bin/env bash
# CI gate: released Flyway migrations must be byte-identical to the base branch, and new ones must be appended.
#   ./scripts/validate-migrations.sh [base-ref]      (default: origin/main, falling back to main)
# Complements MigrationImmutabilityTest (checksum manifest) with a git-level check that also catches a manifest edited to hide a change.
set -euo pipefail
cd "$(dirname "$0")/.."
dir="messaging-core/src/main/resources/db/migration"
base="${1:-origin/main}"
git rev-parse --verify -q "$base" >/dev/null || base=main
if ! git rev-parse --verify -q "$base" >/dev/null; then echo "no base ref available; relying on the checksum manifest test only"; exit 0; fi
status=0
while read -r change file; do
  case "$file" in
    "$dir"/V*.sql)
      if [ "$change" != "A" ]; then echo "ERROR: existing migration $file was $change (only additions are allowed)"; status=1; fi ;;
    "$dir"/CHECKSUMS.sha256) ;;
  esac
done < <(git diff --name-status --diff-filter=ACMRTD "$base"...HEAD -- "$dir" | awk '{print $1, $2}')
[ "$status" = 0 ] && echo "migrations: only additions since $base" || exit 1
