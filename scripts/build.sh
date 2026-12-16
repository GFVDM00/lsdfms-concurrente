#!/usr/bin/env bash
set -euo pipefail
ROOT=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)
shopt -s globstar nullglob
sources=("$ROOT"/src/main/java/**/*.java)
if [[ ${1:-} == --test ]]; then sources+=("$ROOT"/src/test/java/**/*.java); fi
mkdir -p "$ROOT/build"
rm -rf "$ROOT/build/classes"
mkdir -p "$ROOT/build/classes"
javac --release 21 -encoding UTF-8 -d "$ROOT/build/classes" "${sources[@]}"
jar --create --file "$ROOT/build/lsdfms.jar" --main-class pe.edu.unmsm.lsdfms.Main \
    -C "$ROOT/build/classes" . -C "$ROOT/src/main/resources" .
printf 'Compilacion correcta: %s/build/lsdfms.jar\n' "$ROOT"
