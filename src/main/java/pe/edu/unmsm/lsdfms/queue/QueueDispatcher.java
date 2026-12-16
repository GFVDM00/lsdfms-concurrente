package pe.edu.unmsm.lsdfms.queue;

import pe.edu.unmsm.lsdfms.index.IndexEngine;
import pe.edu.unmsm.lsdfms.model.InsurancePolicy;
import pe.edu.unmsm.lsdfms.pack.PackEngine;
import pe.edu.unmsm.lsdfms.storage.StorageEngine;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * Despachador de peticiones en segundo plano (Consumidor de la cola sincronizada).
 * Procesa secuencialmente las mutaciones sobre el StorageEngine para garantizar
 * consistencia y evitar carreras de escritura (RNF-02).
 *
 * Tambien coordina el ciclo de mantenimiento (RF-07) ejecutando PACK() e INDEX()
 * de manera sincronizada sobre el archivo activo y la Metadata.
 */
public class QueueDispatcher implements Runnable {

    private final ThreadSafeRequestQueue queue;
    private final StorageEngine storageEngine;
    private final AtomicBoolean running;

    private PackEngine packEngine;
    private IndexEngine indexEngine;

    private Thread workerThread;
    private final ReentrantReadWriteLock dataLock = new ReentrantReadWriteLock(true);
    private int packThreads = Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors()));
    private final java.util.concurrent.atomic.LongAdder completed = new java.util.concurrent.atomic.LongAdder();
    private final java.util.concurrent.atomic.LongAdder failed = new java.util.concurrent.atomic.LongAdder();
    private final java.util.concurrent.atomic.DoubleAdder waitMillis = new java.util.concurrent.atomic.DoubleAdder();
    private final java.util.concurrent.atomic.DoubleAdder processingMillis = new java.util.concurrent.atomic.DoubleAdder();
    public long getCompletedCount() { return completed.sum(); }
    public long getFailedCount() { return failed.sum(); }
    public double getWaitMillis() { return waitMillis.sum(); }
    public double getProcessingMillis() { return processingMillis.sum(); }

    public ReentrantReadWriteLock getDataLock() { return dataLock; }
    public void setPackThreads(int threads) {
        if (threads < 1 || threads > 256) throw new IllegalArgumentException("Hilos PACK fuera de rango");
        packThreads = threads;
    }

    public QueueDispatcher(ThreadSafeRequestQueue queue, StorageEngine storageEngine) {
        this.queue = queue;
        this.storageEngine = storageEngine;
        this.running = new AtomicBoolean(false);
    }

    public void setPackEngine(PackEngine packEngine) {
        this.packEngine = packEngine;
    }

    public void setIndexEngine(IndexEngine indexEngine) {
        this.indexEngine = indexEngine;
    }

    public synchronized void start() {
        if (running.compareAndSet(false, true)) {
            workerThread = new Thread(this, "QueueDispatcher-Worker");
            workerThread.setDaemon(true);
            workerThread.start();
        }
    }

    public synchronized void stop() {
        queue.close();
    }

    public void awaitTermination() throws InterruptedException {
        Thread worker = workerThread;
        if (worker != null) worker.join();
    }

    @Override
    public void run() {
        try {
        while (true) {
            try {
                RequestCommand<?> command = queue.dequeue(500, TimeUnit.MILLISECONDS);
                if (command == null) {
                    if (queue.isClosed()) break;
                    continue;
                }

                dataLock.writeLock().lock();
                try {
                    if (command.begin()) {
                        processCommand(command);
                        if (command.getState() == RequestCommand.State.COMPLETED) completed.increment(); else failed.increment();
                        waitMillis.add(command.getQueueWaitMs()); processingMillis.add(command.getProcessingMs());
                        if (command.getType().name().startsWith("MAINTENANCE") || command.getState() == RequestCommand.State.FAILED) {
                            System.out.printf(java.util.Locale.ROOT, "{\"level\":\"%s\",\"requestId\":\"%s\",\"operation\":\"%s\",\"state\":\"%s\",\"queueMs\":%.3f,\"processingMs\":%.3f}%n",
                                    command.getState() == RequestCommand.State.FAILED ? "ERROR" : "INFO", command.getRequestId(), command.getType(), command.getState(), command.getQueueWaitMs(), command.getProcessingMs());
                        }
                    }
                } finally { dataLock.writeLock().unlock(); }

            } catch (InterruptedException e) {
                // Cerrar admision y drenar incluso si alguien interrumpe al consumidor.
                queue.close();
            } catch (Exception e) {
                System.err.println("[QueueDispatcher] Error no controlado: " + e.getMessage());
            }
        }
        } finally { running.set(false); }
    }

    private void processCommand(RequestCommand<?> command) {
        try {
            switch (command.getType()) {
                case INSERT -> {
                    InsurancePolicy policy = (InsurancePolicy) command.getPayload();
                    long offset = storageEngine.insert(policy);
                    command.complete(ResponseResult.ok("Registro insertado exitosamente", offset, policy));
                }
                case DELETE_LOGICAL -> {
                    long offset = command.getTargetOffset();
                    boolean deleted = storageEngine.markAsDeleted(offset);
                    if (deleted) {
                        command.complete(ResponseResult.ok("Registro marcado para borrado", offset, null));
                    } else {
                        command.complete(ResponseResult.error("El registro en offset " + offset + " ya estaba eliminado o no existe"));
                    }
                }
                case UPDATE -> {
                    long oldOffset = command.getTargetOffset();
                    InsurancePolicy updatedPolicy = (InsurancePolicy) command.getPayload();
                    long newOffset = storageEngine.update(oldOffset, updatedPolicy);
                    command.complete(ResponseResult.ok("Registro actualizado exitosamente", newOffset, updatedPolicy));
                }
                case MAINTENANCE_PACK -> {
                    // Coordinacion RF-07: Compactacion con Anderson
                    if (packEngine != null) {
                        long activeKept = packEngine.pack(storageEngine, packThreads);
                        command.complete(ResponseResult.ok("PACK completado: " + activeKept
                                + " registros activos retenidos", -1, activeKept));
                    } else {
                        command.complete(ResponseResult.error(
                                "PACK no configurado en el servidor"));
                    }
                }
                case MAINTENANCE_INDEX -> {
                    // Coordinacion RF-07: Reindexacion con Jerson
                    if (indexEngine != null) {
                        rebuildIndexes();
                        command.complete(ResponseResult.ok("INDEX completado: indices reconstruidos y sincronizados", -1, null));
                    } else {
                        throw new IllegalStateException("INDEX no configurado");
                    }
                }
                case MAINTENANCE_ALL -> {
                    if (packEngine == null || indexEngine == null) throw new IllegalStateException("Mantenimiento no configurado");
                    long activeKept = packEngine.pack(storageEngine, packThreads);
                    rebuildIndexes();
                    command.complete(ResponseResult.ok("PACK e INDEX completados: " + activeKept + " registros activos", -1, activeKept));
                }
                default -> command.complete(ResponseResult.error("Tipo de operacion no soportada: " + command.getType()));
            }
        } catch (Exception e) {
            command.completeExceptionally(e);
        }
    }

    public boolean isRunning() {
        return running.get();
    }

    private void rebuildIndexes() throws Exception {
        storageEngine.getMetadata().setIndexSynced(false);
        storageEngine.saveMetadata();
        indexEngine.rebuildAllIndexes(storageEngine);
        storageEngine.getMetadata().markIndexesSynchronized();
        storageEngine.saveMetadata();
    }
}
