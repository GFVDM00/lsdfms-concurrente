package pe.edu.unmsm.lsdfms.storage;

import java.io.IOException;
import java.nio.channels.*;
import java.nio.file.*;

/** Un propietario de escritura por dataset, incluso entre JVM independientes. */
final class StorageLease implements AutoCloseable {
    private final FileChannel channel;
    private final FileLock lock;
    StorageLease(Path data) throws IOException {
        channel = FileChannel.open(data.resolveSibling(data.getFileName() + ".lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        try {
            lock = channel.tryLock();
            if (lock == null) throw new IOException("El dataset ya esta abierto por otro proceso");
        } catch (IOException | RuntimeException e) {
            channel.close();
            throw new IOException("No se pudo adquirir el bloqueo exclusivo del dataset", e);
        }
    }
    @Override public void close() throws IOException {
        try { lock.release(); } finally { channel.close(); }
    }
}
