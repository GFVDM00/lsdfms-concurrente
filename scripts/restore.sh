#!/usr/bin/env bash
set -euo pipefail
ROOT=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)
archive=$(realpath -- "${1:?Uso: bash scripts/restore.sh archivo.tar.gz}")
[[ -f "$archive.sha256" ]] || { printf 'Falta %s.sha256\n' "$archive" >&2; exit 1; }
read -r expected _ < "$archive.sha256"
actual=$(sha256sum "$archive"); actual=${actual%% *}
[[ $actual == "$expected" ]] || { printf 'Checksum incorrecto.\n' >&2; exit 1; }
# Verificar que tar puede leerlo antes de detener o modificar el dataset.
tar -tzf "$archive" >/dev/null
while IFS= read -r member; do
    case "$member" in /*|../*|*/../*) printf 'Ruta no valida en backup.\n' >&2; exit 1 ;; esac
done < <(tar -tzf "$archive")
# Guarda el estado actual antes de restaurar.
LSDFMS_BACKUP_KEEP_STOPPED=1 bash "$ROOT/scripts/backup.sh"
compose=(docker compose --project-directory "$ROOT" -f "$ROOT/docker-compose.yml")
"${compose[@]}" stop app
"${compose[@]}" run --rm --no-deps -T --entrypoint sh app -c \
    'rm -rf /app/data/..?* /app/data/.[!.]* /app/data/*; tar --no-same-owner -xzf - -C /app/data' < "$archive"
"${compose[@]}" up -d --wait --wait-timeout 180 app
printf 'Restauracion terminada; consulta el panel y ejecuta INDEX si esta desactualizado.\n'
