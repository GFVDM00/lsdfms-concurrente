# Subir LSDFMS a la nube, paso a paso

## Qué vas a hacer

Una **máquina virtual (VM)** es una computadora Linux alquilada en Internet.
Copiarás este proyecto a esa computadora y Docker lo compilará y ejecutará.
No necesitas instalar Java en la VM: viene dentro de la imagen.

```text
Tu navegador → túnel SSH → VM Ubuntu → Docker → LSDFMS Java
                                             └─ volumen de datos persistente
```

Esta guía utiliza **AWS EC2 y Ubuntu 24.04 LTS**, una sola VM. Los comandos del
servidor también sirven en una VM Ubuntu de Azure o Google Cloud.

## 1. Comprobarlo primero en tu computadora

Abre una terminal dentro del proyecto:

```bash
cd /home/elesel/Escritorio/lsdfms-concurrente
bash deploy.sh start
```

Abre **http://localhost:8080**. Deberías ver el panel LSDFMS, los recursos y el
formulario de pólizas. El proceso queda en segundo plano.

```bash
bash deploy.sh status
bash deploy.sh logs
```

Con `Ctrl+C` sales de la vista de logs; la aplicación sigue ejecutándose.
Para detenerla: `bash deploy.sh stop`.

## 2. Crear la máquina en AWS

En la consola de AWS, elige una región y entra a **EC2 → Instances → Launch instance**:

| Campo | Valor inicial orientativo |
|---|---|
| Name | `lsdfms` |
| AMI / sistema operativo | Ubuntu Server **24.04 LTS**, arquitectura x86_64 |
| Instance type | `t3.medium`: 2 vCPU y 4 GiB de RAM |
| Key pair | Crear una clave llamada `lsdfms` y descargar el archivo `.pem` |
| Almacenamiento | 30 GiB gp3 para comenzar |
| Public IP | Activada |
| Security group | SSH / TCP 22, origen **My IP** |

Consulta el precio que muestra AWS antes de lanzar la VM. Esta configuración
es una recomendación de recursos, no una promesa de capa gratuita.

Pulsa **Launch instance**. Cuando esté **Running** y sus verificaciones estén
correctas, copia su **Public IPv4 address**. En los comandos siguientes,
reemplaza `TU_IP` por ese número. Por ejemplo, un valor con forma `12.34.56.78`.

## 3. Preparar el paquete en TU computadora

```bash
cd /home/elesel/Escritorio/lsdfms-concurrente
bash scripts/package.sh
```

Obtendrás **`build/lsdfms-cloud.tar.gz`**. Incluye el código modificado que tienes
ahora, scripts y documentación. No requiere hacer commit ni subir a GitHub.
Los datos y el archivo `.env` se trasladan por separado si los necesitas.

Si descargaste la clave en `~/Descargas/lsdfms.pem`:

```bash
chmod 400 ~/Descargas/lsdfms.pem
scp -i ~/Descargas/lsdfms.pem build/lsdfms-cloud.tar.gz ubuntu@TU_IP:~/
ssh -i ~/Descargas/lsdfms.pem ubuntu@TU_IP
```

Adapta la ruta de la clave si la guardaste en otro lugar. Al conectar, verás
una terminal cuyo usuario es `ubuntu`: **esa terminal pertenece a la VM**.

## 4. Instalar y arrancar EN LA VM

Ejecuta estos comandos en la terminal de Ubuntu de AWS:

```bash
mkdir -p ~/lsdfms-concurrente
tar -xzf ~/lsdfms-cloud.tar.gz -C ~/lsdfms-concurrente
cd ~/lsdfms-concurrente
sudo bash scripts/cloud-setup.sh
cp .env.example .env
chmod 600 .env
sudo bash deploy.sh start
sudo bash deploy.sh status
curl --fail http://127.0.0.1:8080/api/health
```

El resultado del último comando debe ser `{"status":"UP"}`. El primer arranque
descarga las imágenes Java y compila el proyecto; los siguientes aprovechan la caché.
El comando de despliegue falla si no puede construir o si no obtiene un servidor saludable.

## 5. Abrir el panel de LA NUBE en tu navegador

En **otra terminal de TU computadora**, ejecuta:

```bash
ssh -i ~/Descargas/lsdfms.pem -N -L 18080:127.0.0.1:8080 ubuntu@TU_IP
```

La terminal quedará abierta sin imprimir nada: es normal, mantiene el túnel.
Abre **http://localhost:18080** en tu navegador.

- `localhost:8080`: la instalación local de tu computadora, si está encendida.
- **`localhost:18080`: la instalación de AWS a través del túnel.**

No hace falta abrir el puerto 8080 en AWS para este procedimiento. Puedes compartir
el acceso SSH autorizado con tu equipo para la demostración. Una publicación con
dominio y HTTPS requiere configurar ese dominio y su proxy antes de hacerla pública.

## 6. Usar y configurar el sistema

En el panel: inserta una póliza → ejecuta **INDEX** → busca su ID → modifica o
elimina el registro → ejecuta **PACK + INDEX**. Las solicitudes largas aparecen
en el historial; una respuesta HTTP 202 significa **aceptada y todavía en proceso**.

Para cambiar recursos, edita `.env` en la VM:

```bash
cd ~/lsdfms-concurrente
nano .env
sudo bash deploy.sh restart
```

Configuración inicial: 2 CPU, límite de 2 GiB para el contenedor, 2 hilos PACK
y 64 MB estimados para entradas de INDEX. El heap Java usa hasta aproximadamente
65% del límite del contenedor; la RAM restante queda para memoria nativa y buffers.
El presupuesto del sort es estimado, no un límite absoluto de todo el heap.

Si defines `LSDFMS_API_TOKEN`, introduce el mismo token en **Conexión y acceso**
del panel. `/api/health` permanece disponible para comprobar salud sin token.

## 7. Dónde están los datos y cómo respaldarlos

Docker mantiene volúmenes separados:

| Volumen lógico | Contenido |
|---|---|
| `data` | Archivo activo, índices, metadata, journal y última copia pre-PACK |
| `results` | Datasets experimentales y resultados de benchmarks |
| `work` | Temporales de experimentos |

Recrear el contenedor y actualizar la imagen conserva los volúmenes. Los archivos
de la carpeta `data/` del repositorio no se importan automáticamente al volumen.

### Crear un respaldo del archivo activo

En la VM:

```bash
cd ~/lsdfms-concurrente
sudo bash deploy.sh backup
```

Se detiene la admisión, se termina el trabajo aceptado y se genera un archivo
en `backups/` junto a su `.sha256`. Después se reanuda la aplicación si estaba
encendida. Este backup incluye `data`; los resultados experimentales se copian aparte.

### Restaurar

```bash
sudo bash deploy.sh restore backups/NOMBRE_DEL_BACKUP.tar.gz
```

Se verifica el checksum y se respalda el estado actual antes de restaurar. El
archivo `.sha256` debe estar junto al `.tar.gz`. Si una restauración falla, la
aplicación puede quedar detenida: conserva el backup de seguridad y revisa el error.

Para trasladar los datos de tu Docker local a AWS, crea el backup local y copia
**ambos archivos** a la carpeta `backups/` de la VM con `scp`; luego restaura allí.
Para sacar un respaldo de AWS, copia ambos archivos desde la VM a tu computadora.
Si ejecutaste backup con `sudo`, puedes dar permiso de lectura a esos dos archivos
con `sudo chmod 644 backups/NOMBRE_DEL_BACKUP.tar.gz*` antes de descargarlos.

## 8. Ejecutar un benchmark reproducible EN LA VM

El generador crea un dataset experimental independiente del archivo del panel:

```bash
cd ~/lsdfms-concurrente
sudo docker compose exec -T app java -cp /app/lsdfms.jar \
  pe.edu.unmsm.lsdfms.generator.MassiveDataGenerator \
  --records 100000 --output /app/results/dataset_100k.dat \
  --metadata /app/results/dataset_100k.properties --seed 42 --deleted-percent 10

sudo docker compose exec -T app java -cp /app/lsdfms.jar \
  pe.edu.unmsm.lsdfms.benchmark.BenchmarkRunner \
  --data /app/results/dataset_100k.dat --metadata /app/results/dataset_100k.properties \
  --output /app/results/benchmark_100k.csv --operations pack,index \
  --threads 1,2 --warmup 1 --repetitions 3

mkdir -p results
sudo docker compose cp app:/app/results/benchmark_100k.csv results/
sudo chown "$USER:$USER" results/benchmark_100k.csv
```

Desde tu computadora, descarga el CSV:

```bash
scp -i ~/Descargas/lsdfms.pem ubuntu@TU_IP:~/lsdfms-concurrente/results/benchmark_100k.csv ./
```

Cárgalo en la sección **Benchmarking** del panel. Junto al CSV se generan muestras
originales, JSON de resultados, entorno experimental y gráfica SVG. Para recogerlos
todos, copia `/app/results/.` con `docker compose cp` a una carpeta de la VM.

Para experimentos de mayor tamaño, aumenta gradualmente registros y repeticiones.
En dos vCPU comienza con 1 y 2 hilos. Las VM con CPU por créditos pueden variar su
rendimiento durante cargas sostenidas; registra el tipo de instancia y créditos
para interpretar los resultados. Una mejora de tiempo se declara después de medirla.

## 9. Actualizar y apagar

**Actualizar:** vuelve a generar y copiar el paquete desde tu computadora;
extráelo en la misma carpeta de la VM y ejecuta `sudo bash deploy.sh start`.
Tu `.env` y los volúmenes se conservan. Para cambiar a otra carpeta conserva el
mismo nombre de proyecto Compose o migra con backup/restauración.

**Detener la aplicación:** `sudo bash deploy.sh stop`.

**Dejar de pagar cómputo:** además de detener la aplicación, usa **Stop instance**
en AWS. El disco y otros recursos pueden seguir generando cargos. Al terminar el
proyecto, descarga los respaldos y elimina los recursos que ya no necesites.
Si la IP pública cambia al volver a iniciar, actualiza `TU_IP` en los comandos.

## Problemas frecuentes

| Síntoma | Qué comprobar |
|---|---|
| SSH: timeout | IP pública, VM encendida y regla TCP 22 con tu IP actual |
| SSH: Permission denied | Usuario `ubuntu`, clave de esa VM y `chmod 400` |
| Docker: permission denied | Usa `sudo bash deploy.sh ...` en Ubuntu |
| Puerto local 18080 ocupado | Usa `-L 18081:127.0.0.1:8080` y abre localhost:18081 |
| Panel: token requerido | Introduce el token de `.env` en Conexión y acceso |
| Despliegue unhealthy | Ejecuta `sudo docker compose logs --tail=100 app` |
| Búsqueda devuelve índice desactualizado | Ejecuta INDEX en el panel |
| Ya existe un escritor del dataset | Detén la otra JVM que está utilizando esos archivos |
| No hay espacio | Revisa datasets, temporales de procesos interrumpidos y backups; amplía el disco si es necesario |

**Alcance preparado:** aplicación mononodo multihilo. El coordinador multinodo,
la cola distribuida y el auto-scaling del nivel avanzado requieren otra implementación.
