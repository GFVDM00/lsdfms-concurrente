package pe.edu.unmsm.lsdfms.queue;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Encapsula una peticion de alteracion que viaja a traves de la cola sincronizada.
 * Permite la coordinacion asincrona entre el hilo HTTP productor y el hilo consumidor.
 */
public class RequestCommand<T> {
    public enum State { RECEIVED, QUEUED, PROCESSING, COMPLETED, FAILED, CANCELLED }
    private final String requestId;
    private final RequestType type;
    private final T payload;
    private final long targetOffset;
    private final long timestamp;
    private final CompletableFuture<ResponseResult> futureResponse;
    private final AtomicReference<State> state = new AtomicReference<>(State.RECEIVED);
    private volatile long enqueuedNanos;
    private volatile long startedNanos;
    private volatile long finishedNanos;
    private volatile String failureMessage;

    public RequestCommand(RequestType type, T payload, long targetOffset) {
        this.requestId = UUID.randomUUID().toString();
        this.type = type;
        this.payload = payload;
        this.targetOffset = targetOffset;
        this.timestamp = System.currentTimeMillis();
        this.futureResponse = new CompletableFuture<>();
    }

    public static <T> RequestCommand<T> ofInsert(T payload) {
        return new RequestCommand<>(RequestType.INSERT, payload, -1L);
    }

    public static RequestCommand<Void> ofDelete(long offset) {
        return new RequestCommand<>(RequestType.DELETE_LOGICAL, null, offset);
    }

    public static <T> RequestCommand<T> ofUpdate(long offset, T payload) {
        return new RequestCommand<>(RequestType.UPDATE, payload, offset);
    }

    public String getRequestId() {
        return requestId;
    }

    public RequestType getType() {
        return type;
    }

    public T getPayload() {
        return payload;
    }

    public long getTargetOffset() {
        return targetOffset;
    }

    public long getTimestamp() {
        return timestamp;
    }

    public CompletableFuture<ResponseResult> getFutureResponse() {
        return futureResponse;
    }

    public void complete(ResponseResult result) {
        finishedNanos = System.nanoTime();
        state.set(result.isSuccess() ? State.COMPLETED : State.FAILED);
        this.futureResponse.complete(result);
    }

    public void completeExceptionally(Throwable ex) {
        failureMessage = ex.getMessage();
        finishedNanos = System.nanoTime();
        state.set(State.FAILED);
        this.futureResponse.completeExceptionally(ex);
    }

    void markQueued() {
        if (!state.compareAndSet(State.RECEIVED, State.QUEUED)) {
            throw new IllegalStateException("La solicitud ya fue aceptada: " + requestId);
        }
        enqueuedNanos = System.nanoTime();
    }

    boolean begin() {
        if (!state.compareAndSet(State.QUEUED, State.PROCESSING)) return false;
        startedNanos = System.nanoTime();
        return true;
    }

    boolean cancelPending() {
        if (!state.compareAndSet(State.QUEUED, State.CANCELLED)) return false;
        finishedNanos = System.nanoTime();
        futureResponse.cancel(false);
        return true;
    }

    public State getState() { return state.get(); }
    public String getFailureMessage() { return failureMessage; }
    public double getQueueWaitMs() {
        return enqueuedNanos == 0 ? 0 : ((startedNanos == 0
                ? (finishedNanos == 0 ? System.nanoTime() : finishedNanos) : startedNanos) - enqueuedNanos) / 1_000_000.0;
    }
    public double getProcessingMs() {
        return startedNanos == 0 ? 0 : ((finishedNanos == 0 ? System.nanoTime() : finishedNanos) - startedNanos) / 1_000_000.0;
    }
}
