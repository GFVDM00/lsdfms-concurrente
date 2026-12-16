#!/usr/bin/env bash
set -euo pipefail
ROOT=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)
compose=(docker compose --project-directory "$ROOT" -f "$ROOT/docker-compose.yml")
mkdir -p "$ROOT/backups"
backup="$ROOT/backups/lsdfms-$(date -u +%Y%m%dT%H%M%S)-$$.tar.gz"
was_running=$("${compose[@]}" ps --status running -q app)
cleanup() {
    rm -f "$backup.partial"
    if [[ -n $was_running && ${LSDFMS_BACKUP_KEEP_STOPPED:-0} != 1 ]]; then "${compose[@]}" up -d --wait --wait-timeout 180 app; fi
}
trap cleanup EXIT
"${compose[@]}" stop app
"${compose[@]}" run --rm --no-deps -T --entrypoint tar app -C /app/data -czf - . > "$backup.partial"
mv "$backup.partial" "$backup"
sha256sum "$backup" > "$backup.sha256"
printf 'Backup consistente y checksum: %s\n' "$backup"
