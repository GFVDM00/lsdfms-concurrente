#!/usr/bin/env python3
"""Verificacion real de Docker en un proyecto y volumen aislados (requiere Python 3)."""
import json
import os
from pathlib import Path
import re
import subprocess
import time
import urllib.request

ROOT = Path(__file__).resolve().parent.parent
ENV = dict(os.environ, COMPOSE_PROJECT_NAME=f"lsdfms-check-{os.getpid()}",
           LSDFMS_HOST_PORT="18089", LSDFMS_API_TOKEN="")
COMPOSE = ["docker", "compose", "--project-directory", str(ROOT), "-f", str(ROOT / "docker-compose.yml")]


def run(*args):
    result = subprocess.run(args, cwd=ROOT, env=ENV, check=True, text=True,
                            stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    print(result.stdout, end="", flush=True)
    return result.stdout


def request(path, method="GET", body=None):
    data = None if body is None else json.dumps(body).encode()
    req = urllib.request.Request("http://127.0.0.1:18089" + path, data=data, method=method,
                                 headers={"Content-Type": "application/json"})
    with urllib.request.urlopen(req, timeout=60) as response:
        raw = response.read().decode()
        return json.loads(raw) if response.headers.get_content_type() == "application/json" else raw


def check(condition, message):
    if not condition:
        raise AssertionError(message)
    print("OK:", message, flush=True)


try:
    run(*COMPOSE, "up", "-d", "--no-build", "--wait", "--wait-timeout", "180")
    check("Gestionar póliza" in request("/"), "panel servido desde el JAR")
    policy = dict(id=901, dni="12345678", titular='Prueba "Docker"', tipoSeguro="Salud",
                  departamento="Lima", prima=10.5, fechaEmision="2026-01-01")
    request("/api/policies", "POST", policy)
    check(request("/api/status")["activeRecords"] == 1, "insercion persistente")
    output = run("bash", "scripts/backup.sh")
    match = re.search(r"Backup consistente y checksum: (.+\.tar\.gz)", output)
    check(match is not None, "backup consistente con checksum generado")
    archive = match.group(1)
    policy["id"] = 902
    request("/api/policies", "POST", policy)
    run(*COMPOSE, "restart", "app")
    for _ in range(60):
        try:
            status = request("/api/status")
            break
        except (OSError, ValueError):
            time.sleep(1)
    else:
        raise AssertionError("No reinicio el servidor")
    check(status["activeRecords"] == 2, "reinicio conserva las dos polizas")
    run("bash", "scripts/restore.sh", archive)
    check(request("/api/status")["activeRecords"] == 1, "restauracion recupera exactamente el backup")
    request("/api/maintenance", "POST")
    check(request("/api/search?column=id&key=901")["titular"] == 'Prueba "Docker"', "PACK + INDEX y busqueda tras restaurar")
    check(request("/api/metrics")["completed"] >= 1, "metricas de operaciones reales")
    print("Docker smoke: todas las comprobaciones pasaron.", flush=True)
finally:
    # Solo elimina los recursos de este proyecto de prueba, creado arriba.
    run(*COMPOSE, "down", "--volumes")
