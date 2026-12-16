package pe.edu.unmsm.lsdfms.queue;

import pe.edu.unmsm.lsdfms.model.InsurancePolicy;
import pe.edu.unmsm.lsdfms.storage.Metadata;
import pe.edu.unmsm.lsdfms.storage.StorageEngine;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

/** Cierre con productores bloqueados, cancelacion y drenaje de solicitudes aceptadas. */
public final class QueueLifecycleTest {
    public static void main(String[] args) throws Exception {
        ThreadSafeRequestQueue queue = new ThreadSafeRequestQueue(2);
        RequestCommand<?> first = RequestCommand.ofInsert("first");
        RequestCommand<?> second = RequestCommand.ofInsert("second");
        queue.enqueue(first); queue.enqueue(second);
        check(!queue.enqueue(RequestCommand.ofInsert("full"), 5, TimeUnit.MILLISECONDS), "timeout en buffer lleno");
        check(queue.cancel(first.getRequestId()), "cancelar pendiente");
        check(first.getFutureResponse().isCancelled(), "futuro cancelado");
        RequestCommand<?> third = RequestCommand.ofInsert("third"); queue.enqueue(third);
        CountDownLatch entered = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread producer = new Thread(() -> {
            entered.countDown();
            try { queue.enqueue(RequestCommand.ofInsert("blocked")); }
            catch (Throwable e) { failure.set(e); }
        });
        producer.start(); check(entered.await(2, TimeUnit.SECONDS), "productor iniciado");
        queue.close(); producer.join(2000);
        check(!producer.isAlive() && failure.get() instanceof RejectedExecutionException, "cierre despierta productores");
        check(queue.dequeue() == second && queue.dequeue() == third && queue.dequeue() == null, "FIFO y drenaje tras cerrar");

        ThreadSafeRequestQueue drain = new ThreadSafeRequestQueue(100);
        MemoryStorage storage = new MemoryStorage();
        QueueDispatcher dispatcher = new QueueDispatcher(drain, storage);
        java.util.List<RequestCommand<?>> commands = new java.util.ArrayList<>();
        for (int i = 0; i < 100; i++) {
            RequestCommand<?> command = RequestCommand.ofInsert(new InsurancePolicy(i, "1", "Persona", "Salud", "Lima", 1, "2026-01-01"));
            commands.add(command); drain.enqueue(command);
        }
        dispatcher.start(); dispatcher.stop(); dispatcher.awaitTermination();
        for (RequestCommand<?> command : commands) check(command.getFutureResponse().get(1, TimeUnit.SECONDS).isSuccess(), "solicitud completada al apagar");
        check(storage.count == 100 && !dispatcher.isRunning(), "sin perdida en cierre");
        System.out.println("QueueLifecycleTest: OK");
    }
    private static void check(boolean value, String message) { if (!value) throw new AssertionError(message); }
    private static final class MemoryStorage implements StorageEngine {
        long count;
        private final Metadata metadata = new Metadata();
        public long insert(InsurancePolicy policy) { return count++; }
        public InsurancePolicy readAt(long offset) { return null; }
        public boolean markAsDeleted(long offset) { return false; }
        public long getFileSize() { return count; }
        public Metadata getMetadata() { return metadata; }
        public void saveMetadata() {}
        public void close() {}
    }
}
