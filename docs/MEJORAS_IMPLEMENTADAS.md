# Mejoras implementadas y verificación

Referencia: `plan_mejora_lsdfms_concurrente.md` del escritorio. Fecha: 2026-12-16.

## Cambios implementados

- **Cola:** cierre de admisión, drenaje sin interrumpir el trabajo, timeouts que
  incluyen la adquisición del lock, cancelación pendiente y liberación de capacidad,
  detección del reencolado del mismo comando y historial reciente acotado.
- **HTTP:** rechazo 503 por saturación, seguimiento mediante ID y respuesta 202 para
  operaciones largas, endpoints de historial/cancelación, cuerpo limitado, parser
  JSON con escapes, rutas estáticas verificadas y token Bearer configurable.
- **Coordinación:** un consumidor de mutaciones; PACK + INDEX es una única solicitud.
  El lock de lectura/escritura evita búsquedas durante la sustitución de offsets.
  La API rechaza búsquedas sobre índices desactualizados. El estado muestra
  `snapshotOnly=true` cuando ofrece el último snapshot durante mantenimiento.
- **Persistencia:** se eliminó el fallback silencioso a memoria. UPDATE valida antes
  de modificar y revierte ante errores. Un undo journal con checksum permite
  restaurar EOF y la bandera original tras una JVM interrumpida. Un bloqueo de archivo
  impide dos motores escritores sobre el mismo dataset.
- **Almacenamiento masivo:** los offsets pasan de un `HashSet` completo en RAM a
  una tabla ordenada temporal en disco, con caché de 4096 entradas. La validación
  de límites tiene búsqueda O(log n); la lectura física del registro sigue usando
  seek. El archivo de offsets se reconstruye al iniciar, no es una fuente de verdad.
- **INDEX:** escaneo buffered, sort externo con runs limitados, fusión jerárquica
  de hasta 16 lectores y presupuesto estimado repartido entre workers activos.
  Conserva el formato `.idx` y el desempate por offset. El pool efectivo no supera
  el número de columnas, aunque el reporte conserva los hilos solicitados.
- **PACK:** 1..256 hilos, buffers configurables mediante constructor, validación
  buffered de la fusión y tiempos por etapa. El adaptador exige publicación atómica,
  valida la salida, intenta rollback y conserva la última copia pre-PACK `.bak`.
- **Benchmarking:** misma tubería de producción con 1 hilo como baseline PACK/INDEX,
  referencia PACK secuencial independiente para verificar contenido, SHA-256 de
  salidas, orden de configuraciones mezclado con seed 42, warm-up, muestras originales,
  mediana/promedio/desviación, throughput, CSV/JSON/SVG y entorno de ejecución.
- **Monitoreo e interfaz:** panel de CRUD, búsqueda, mantenimiento, cola, recursos,
  historial, cancelación y carga de CSV con gráficas de speedup y estimación de
  costo de cómputo. `/api/metrics` y `/metrics` exponen mediciones reales.
- **Operación:** JAR ejecutable, Docker multietapa con JDK/JRE 21, usuario no root,
  límites de recursos, volúmenes, healthcheck, scripts de despliegue, paquete
  transferible y backup/restauración con checksum y aplicación detenida.

## Comprobaciones reproducibles

```bash
bash scripts/test.sh
node --check src/main/resources/public/app.js
docker compose config --quiet
bash deploy.sh start
python3 scripts/docker-smoke.py
```

Se ejecutaron las **12 pruebas Java**: concurrencia de 5000 solicitudes,
benchmark, generador, INDEX (incluida fusión multinivel con presupuesto pequeño),
PACK, adaptación de PACK, integridad, ciclo de vida de la cola, integración HTTP,
fiabilidad HTTP, regresión de almacenamiento y recuperación de almacenamiento.
La recuperación se comprobó con una JVM hija terminada con `Runtime.halt(17)`.

La prueba Docker aislada comprobó: panel en el JAR, inserción, respaldo con
checksum, persistencia tras reinicio, restauración del estado exacto y PACK + INDEX
con búsqueda posterior. El despliegue local quedó saludable.

## Cómo interpretar las mediciones

- La nueva baseline PACK usa las mismas etapas y garantías que la versión paralela.
  Los speedups anteriores contra `SequentialPackEngine` no son directamente comparables.
- Los tiempos cronometrados excluyen preparación y comprobación de hashes. Los
  tiempos CPU de las muestras se capturan para el proceso y deben interpretarse
  según el intervalo registrado, no como una medición de cada worker.
- Las cachés del sistema operativo no se vacían; las copias previas al cronometraje
  influyen en su estado. La política queda registrada como warm/uncontrolled.
- P95 se publica con al menos 100 muestras y P99 con al menos 1000. Son umbrales
  conservadores del reporte, no garantías estadísticas universales.
- Las eficiencias usan los hilos solicitados. Configurar ocho hilos para cuatro
  columnas no crea ocho tareas útiles.
- El presupuesto INDEX limita las entradas estimadas del sort; existen además
  buffers, claves de fusión, payloads y objetos de la JVM.

## Alcance que aún necesita trabajo o infraestructura

El plan contiene 17 fases y funcionalidades avanzadas. Esta entrega prepara y
verifica el núcleo mononodo y su despliegue reproducible; no certifica todas sus
casillas como terminadas. Quedan:

- Crear la VM real, desplegar allí y medir local/cloud y precios reales.
- Una campaña masiva con distintos volúmenes, porcentajes de eliminados,
  profiling JFR y escalabilidad fuerte/débil; no se declara speedup sin esa evidencia.
- INDEX incremental, búsquedas por rango/múltiples resultados y publicación
  transaccional de una generación completa de índices.
- Cola persistente y deduplicación durable de reintentos HTTP. El historial es
  en memoria; las solicitudes pendientes se drenan en apagados normales, pero
  no se recuperan automáticamente después de una terminación forzada.
- Roles de usuarios, publicación pública HTTPS con dominio y recuperación frente
  a fallos físicos del disco. La prueba de halt cubre caída de proceso; no garantiza
  atomicidad frente a cortes eléctricos en cualquier sistema de archivos.
- Coordinador, trabajadores, cola distribuida, balanceo multinodo y auto-scaling.
- Prometheus/Grafana desplegados y análisis científico completo del artículo.

Guía para completar el despliegue real: [DESPLIEGUE_NUBE.md](DESPLIEGUE_NUBE.md).
