#!/usr/bin/env bash
set -euo pipefail
ROOT=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
action=${1:-start}
# Compatibilidad con deploy.sh 8080 [stop].
if [[ $action =~ ^[0-9]+$ ]]; then export LSDFMS_HOST_PORT=$action; action=${2:-start}; fi
compose=(docker compose --project-directory "$ROOT" -f "$ROOT/docker-compose.yml")
if ! docker compose version >/dev/null 2>&1; then
    printf 'Instala Docker y Compose: sudo bash scripts/cloud-setup.sh\n' >&2
    exit 1
fi
case "$action" in
    start|restart)
        if [[ ! -f "$ROOT/.env" ]]; then cp "$ROOT/.env.example" "$ROOT/.env"; chmod 600 "$ROOT/.env"; fi
        "${compose[@]}" up -d --build --wait --wait-timeout 180
        printf 'LSDFMS iniciado. Estado: bash deploy.sh status\nGuia: docs/DESPLIEGUE_NUBE.md\n'
        ;;
    stop) "${compose[@]}" stop app ;;
    status) "${compose[@]}" ps ;;
    logs) "${compose[@]}" logs --tail=100 -f app ;;
    backup) bash "$ROOT/scripts/backup.sh" ;;
    restore) bash "$ROOT/scripts/restore.sh" "${2:?Uso: bash deploy.sh restore archivo.tar.gz}" ;;
    *) printf 'Uso: bash deploy.sh {start|restart|stop|status|logs|backup|restore ARCHIVO}\n' >&2; exit 2 ;;
esac
