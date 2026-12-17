# Despliegue en Microsoft Azure (Azure for Students)

Complementa a [`DESPLIEGUE_NUBE.md`](DESPLIEGUE_NUBE.md), que explica el mismo
procedimiento en AWS. Aquí se documenta el despliegue real realizado en Azure
el 17/12/2026 y la evidencia de rendimiento obtenida en la nube (RNF-04).

```text
Navegador ──HTTP:8080──► VM Ubuntu (Azure) ──► Docker ──► LSDFMS Java
                         NSG: 22 solo IP propia            └─ volúmenes data/results/work
                              8080 público + token Bearer
```

## 1. Recursos creados

| Recurso | Valor |
|---|---|
| Suscripción | Azure for Students |
| Región | Chile Central (`chilecentral`) |
| Grupo de recursos | `rg-lsdfms` |
| VM | `vm-lsdfms`, Ubuntu 24.04 LTS, `Standard_B2as_v2` (2 vCPU AMD, 8 GiB RAM) |
| Disco | 30 GiB |
| Red | IP pública estándar; NSG `vm-lsdfmsNSG` |

> `Standard_B2s` no tenía capacidad en Chile Central (`SkuNotAvailable`);
> `Standard_B2as_v2` es el equivalente disponible.

## 2. Crear la VM con Azure CLI

Desde tu computadora, con `az login` hecho:

```bash
az group create -n rg-lsdfms -l chilecentral

az vm create -g rg-lsdfms -n vm-lsdfms --image Ubuntu2404 \
  --size Standard_B2as_v2 --admin-username azureuser \
  --ssh-key-values ~/.ssh/id_rsa.pub --public-ip-sku Standard \
  --nsg-rule NONE --os-disk-size-gb 30

# SSH solo desde tu IP pública actual
az network nsg rule create -g rg-lsdfms --nsg-name vm-lsdfmsNSG -n ssh-mi-ip \
  --priority 1000 --access Allow --protocol Tcp --destination-port-ranges 22 \
  --source-address-prefixes TU_IP_PUBLICA/32
```

La IP de la VM aparece en `publicIpAddress`. En adelante: `IP_VM`.

## 3. Copiar el proyecto e instalar Docker

```bash
# En tu computadora (Git Bash o Linux), desde la raíz del repositorio
git archive --format=tar.gz -o lsdfms-cloud.tar.gz HEAD
scp lsdfms-cloud.tar.gz azureuser@IP_VM:~/
ssh azureuser@IP_VM

# En la VM
mkdir -p ~/lsdfms-concurrente
tar -xzf ~/lsdfms-cloud.tar.gz -C ~/lsdfms-concurrente
cd ~/lsdfms-concurrente
sudo bash scripts/cloud-setup.sh
```

> **Windows:** con `core.autocrlf=true` los scripts podían llegar con CRLF y
> fallar en Linux (`set: pipefail: invalid option name`). El archivo
> `.gitattributes` fuerza LF en `*.sh`, `*.yml`, `Dockerfile`, etc. Si usas una
> copia antigua, corrígela en la VM con:
> `find . -name "*.sh" -o -name "*.yml" -o -name Dockerfile | xargs sed -i 's/\r$//'`

## 4. Configurar `.env` y arrancar

```bash
cp .env.example .env && chmod 600 .env
TOKEN=$(openssl rand -hex 16)
sed -i "s/^LSDFMS_HOST=.*/LSDFMS_HOST=0.0.0.0/;
        s/^LSDFMS_API_TOKEN=.*/LSDFMS_API_TOKEN=$TOKEN/;
        s/^LSDFMS_MEMORY_LIMIT=.*/LSDFMS_MEMORY_LIMIT=5g/;
        s/^LSDFMS_INDEX_MEMORY_MB=.*/LSDFMS_INDEX_MEMORY_MB=256/" .env
echo "Token de acceso: $TOKEN"     # guárdalo; NO se versiona (.env está en .gitignore)
sudo bash deploy.sh start
curl --fail http://127.0.0.1:8080/api/health    # {"status":"UP"}
```

Ajustes respecto de `.env.example`: la VM tiene 8 GiB, así que el contenedor
puede usar 5 GiB y el sort de INDEX 256 MB.

## 5. Acceso público protegido con token

```bash
az network nsg rule create -g rg-lsdfms --nsg-name vm-lsdfmsNSG -n app-8080-publico \
  --priority 1010 --access Allow --protocol Tcp --destination-port-ranges 8080 \
  --source-address-prefixes '*'
```

- Panel: `http://IP_VM:8080`. Introduce el token en **Conexión y acceso**.
- Todas las rutas `/api/*` (excepto `/api/health`) y `/metrics` exigen
  `Authorization: Bearer <token>`; la comparación es en tiempo constante.
- Verificación realizada:

| Petición | Resultado |
|---|---|
| `GET /api/health` | 200 `{"status":"UP"}` |
| `GET /` (panel) | 200 |
| `GET /api/status` sin token | 401 `Token de acceso requerido` |
| `GET /api/status` con token incorrecto | 401 |
| `GET /api/status` con token correcto | 200 |

> El tráfico es HTTP sin cifrar: el token viaja en claro. Es aceptable para una
> demostración temporal; para uso prolongado usa el túnel SSH
> (`ssh -N -L 18080:127.0.0.1:8080 azureuser@IP_VM`) o un proxy HTTPS.

## 6. Benchmark en la nube (evidencia HPC)

```bash
sudo docker compose exec -T app java -cp /app/lsdfms.jar \
  pe.edu.unmsm.lsdfms.generator.MassiveDataGenerator --records 100000 \
  --output /app/results/dataset_100k.dat --metadata /app/results/dataset_100k.properties \
  --seed 42 --deleted-percent 10

sudo docker compose exec -T app java -cp /app/lsdfms.jar \
  pe.edu.unmsm.lsdfms.benchmark.BenchmarkRunner \
  --data /app/results/dataset_100k.dat --metadata /app/results/dataset_100k.properties \
  --output /app/results/benchmark_100k.csv --operations pack,index \
  --threads 1,2 --warmup 1 --repetitions 3
```

Entorno: Linux 7.0.0-1020-azure, 2 procesadores, OpenJDK 21.0.13, heap máx.
3.25 GiB, commit `c79e259`. Dataset 100k (89,941 activos, 10,059 eliminados,
10.5 MB), generado a 94,518 registros/s.

| Operación | Hilos | Mediana (ms) | Desv. (ms) | Speedup | Eficiencia | Registros/s |
|---|---:|---:|---:|---:|---:|---:|
| PACK | 1 | 107.22 | 11.26 | 1.000 | 1.000 | 932,698 |
| PACK | 2 | 81.17 | 22.77 | **1.321** | 0.660 | 1,231,931 |
| INDEX | 1 | 430.97 | 22.12 | 1.000 | 1.000 | 232,036 |
| INDEX | 2 | 412.58 | 19.17 | 1.045 | 0.522 | 242,375 |

Archivos originales en [`evidencia-azure/`](evidencia-azure/): CSV resumen,
muestras por iteración, JSON, entorno experimental y gráfica SVG.

**Lectura:** con 2 vCPU, PACK obtiene 1.32× de speedup. INDEX apenas mejora
con 2 hilos porque tiene 4 columnas y solo 2 núcleos; además, una VM de serie B
tiene CPU por créditos y su rendimiento puede variar en cargas sostenidas.
Los tiempos no son comparables 1:1 con `RESULTADOS_BENCHMARK.md` (laptop, código
anterior a las optimizaciones de esta rama).

## 7. Operación y costos

```bash
sudo bash deploy.sh status | logs | restart | backup
```

Azure no ofrece apagado automático programado en `chilecentral`; apágala a mano:

```bash
az vm deallocate -g rg-lsdfms -n vm-lsdfms   # detiene el cobro de cómputo, conserva el disco
az vm start      -g rg-lsdfms -n vm-lsdfms   # la IP pública estándar se conserva
az group delete  -n rg-lsdfms --yes          # elimina todo al terminar el proyecto
```
