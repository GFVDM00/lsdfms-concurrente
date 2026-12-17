#!/usr/bin/env bash
set -euo pipefail
if [[ $EUID -ne 0 ]]; then printf 'Ejecuta: sudo bash scripts/cloud-setup.sh\n' >&2; exit 1; fi
if ! command -v apt-get >/dev/null; then printf 'Este instalador requiere Ubuntu 24.04 LTS.\n' >&2; exit 1; fi
apt-get update
apt-get install -y docker.io docker-compose-v2 ca-certificates curl
systemctl enable --now docker
docker compose version
printf '\nInstalacion terminada. Inicia con: sudo bash deploy.sh start\n'
