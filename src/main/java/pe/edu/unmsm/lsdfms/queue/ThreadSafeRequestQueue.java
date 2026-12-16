package pe.edu.unmsm.lsdfms.queue;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

/** Buffer FIFO acotado. close() cierra admision y permite drenar lo aceptado. */
public class ThreadSafeRequestQueue {
    private final RequestCommand<?>[] items;
    private int count, putIndex, takeIndex;
    private boolean closed;
    private long enqueued, dequeued, rejected, cancelled;
    private final ReentrantLock lock = new ReentrantLock(true);
    private final Condition notEmpty = lock.newCondition();
    private final Condition notFull = lock.newCondition();
    // Retiene pendientes y como maximo 1000 + capacidad solicitudes recientes.
    private final LinkedHashMap<String, RequestCommand<?>> history = new LinkedHashMap<>();

    public ThreadSafeRequestQueue(int capacity) {
        if (capacity <= 0) throw new IllegalArgumentException("La capacidad debe ser positiva");
        items = new RequestCommand<?>[capacity];
    }

    public void enqueue(RequestCommand<?> command) throws InterruptedException {
        java.util.Objects.requireNonNull(command, "command");
        lock.lockInterruptibly();
        try {
            while (count == items.length && !closed) notFull.await();
            checkOpen();
            add(command);
        } finally { lock.unlock(); }
    }

    public boolean enqueue(RequestCommand<?> command, long timeout, TimeUnit unit) throws InterruptedException {
        java.util.Objects.requireNonNull(command, "command");
        long nanos = unit.toNanos(timeout);
        long started = System.nanoTime();
        if (!lock.tryLock(Math.max(0, nanos), TimeUnit.NANOSECONDS)) return false;
        try {
            nanos -= System.nanoTime() - started;
            while (count == items.length && !closed) {
                if (nanos <= 0) { rejected++; return false; }
                nanos = notFull.awaitNanos(nanos);
            }
            checkOpen();
            add(command);
            return true;
        } finally { lock.unlock(); }
    }

    private void checkOpen() {
        if (closed) { rejected++; throw new RejectedExecutionException("La cola esta cerrada"); }
    }

    private void add(RequestCommand<?> command) {
        command.markQueued();
        items[putIndex] = command;
        putIndex = (putIndex + 1) % items.length;
        count++; enqueued++;
        history.put(command.getRequestId(), command);
        var iterator = history.values().iterator();
        while (history.size() > items.length + 1000 && iterator.hasNext()) {
            if (iterator.next().getFutureResponse().isDone()) iterator.remove();
        }
        notEmpty.signal();
    }

    public RequestCommand<?> dequeue() throws InterruptedException {
        lock.lockInterruptibly();
        try {
            while (count == 0 && !closed) notEmpty.await();
            return remove();
        } finally { lock.unlock(); }
    }

    public RequestCommand<?> dequeue(long timeout, TimeUnit unit) throws InterruptedException {
        long nanos = unit.toNanos(timeout);
        long started = System.nanoTime();
        if (!lock.tryLock(Math.max(0, nanos), TimeUnit.NANOSECONDS)) return null;
        try {
            nanos -= System.nanoTime() - started;
            while (count == 0 && !closed) {
                if (nanos <= 0) return null;
                nanos = notEmpty.awaitNanos(nanos);
            }
            return remove();
        } finally { lock.unlock(); }
    }

    private RequestCommand<?> remove() {
        if (count == 0) return null;
        RequestCommand<?> result = items[takeIndex];
        items[takeIndex] = null;
        takeIndex = (takeIndex + 1) % items.length;
        count--; dequeued++;
        notFull.signal();
        return result;
    }

    /** Cancela solo solicitudes aun en el buffer; libera capacidad inmediatamente. */
    public boolean cancel(String requestId) {
        lock.lock();
        try {
            for (int i = 0; i < count; i++) {
                int position = (takeIndex + i) % items.length;
                if (!items[position].getRequestId().equals(requestId)) continue;
                if (!items[position].cancelPending()) return false;
                for (int j = i; j < count - 1; j++) {
                    items[(takeIndex + j) % items.length] = items[(takeIndex + j + 1) % items.length];
                }
                putIndex = (putIndex - 1 + items.length) % items.length;
                items[putIndex] = null;
                count--; cancelled++;
                notFull.signalAll();
                return true;
            }
            return false;
        } finally { lock.unlock(); }
    }

    public void close() {
        lock.lock();
        try { closed = true; notEmpty.signalAll(); notFull.signalAll(); }
        finally { lock.unlock(); }
    }

    public List<RequestCommand<?>> recentRequests() {
        lock.lock();
        try { return new ArrayList<>(history.values()); }
        finally { lock.unlock(); }
    }
    public boolean isClosed() { lock.lock(); try { return closed; } finally { lock.unlock(); } }
    public int size() { lock.lock(); try { return count; } finally { lock.unlock(); } }
    public int capacity() { return items.length; }
    public boolean isEmpty() { return size() == 0; }
    public boolean isFull() { return size() == items.length; }
    public long getTotalEnqueuedCount() { lock.lock(); try { return enqueued; } finally { lock.unlock(); } }
    public long getTotalDequeuedCount() { lock.lock(); try { return dequeued; } finally { lock.unlock(); } }
    public long getRejectedCount() { lock.lock(); try { return rejected; } finally { lock.unlock(); } }
    public long getCancelledCount() { lock.lock(); try { return cancelled; } finally { lock.unlock(); } }
}
