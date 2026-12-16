#!/usr/bin/env bash
set -euo pipefail
ROOT=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)
mkdir -p "$ROOT/build"
tar --exclude='*.iml' -czf "$ROOT/build/lsdfms-cloud.tar.gz" -C "$ROOT" \
    src scripts docs Dockerfile docker-compose.yml .dockerignore .env.example deploy.sh README.md
sha256sum "$ROOT/build/lsdfms-cloud.tar.gz" > "$ROOT/build/lsdfms-cloud.tar.gz.sha256"
sha256sum "$ROOT/build/lsdfms-cloud.tar.gz"
printf 'Paquete listo: build/lsdfms-cloud.tar.gz (incluye tus cambios locales).\n'
