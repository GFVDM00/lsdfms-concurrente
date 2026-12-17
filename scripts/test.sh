#!/usr/bin/env bash
set -euo pipefail
ROOT=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)
bash "$ROOT/scripts/build.sh" --test
java -ea -cp "$ROOT/build/classes" pe.edu.unmsm.lsdfms.queue.QueueConcurrencyTest
shopt -s globstar nullglob
for source in "$ROOT"/src/test/java/**/*Test.java; do
    class=${source#"$ROOT/src/test/java/"}
    class=${class%.java}
    class=${class//\//.}
    printf '\nEjecutando %s\n' "$class"
    java -ea -cp "$ROOT/build/classes" "$class"
done
