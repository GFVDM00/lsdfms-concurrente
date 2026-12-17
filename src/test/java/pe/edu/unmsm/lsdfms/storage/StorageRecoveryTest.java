package pe.edu.unmsm.lsdfms.storage;

import pe.edu.unmsm.lsdfms.model.InsurancePolicy;
import java.io.*;
import java.nio.file.*;
import java.util.concurrent.TimeUnit;

/** Recuperacion despues de una JVM terminada con halt durante una mutacion. */
public final class StorageRecoveryTest {
    public static void main(String[] args) throws Exception {
        if (args.length > 0) { crash(Path.of(args[0])); return; }
        Path root = Files.createTempDirectory("storage-recovery-");
        Path data = root.resolve("policies.dat"), meta = root.resolve("meta.properties");
        try {
            try (RafStorageEngine storage = new RafStorageEngine(data.toFile(), meta.toFile())) {
                storage.insert(policy(1));
                storage.getMetadata().markIndexesSynchronized(); storage.saveMetadata();
                try { new RafStorageEngine(data.toFile(), meta.toFile()); throw new AssertionError("Se admitieron dos escritores"); }
                catch (IOException expected) { /* bloqueo entre instancias */ }
                Files.delete(meta); Files.createDirectory(meta);
                try { storage.update(0, policy(2)); throw new AssertionError("Update deberia fallar"); }
                catch (IOException expected) { /* persistencia de metadata falla */ }
                check(storage.readAt(0).getId() == 1 && !storage.readAt(0).isDeleted(), "update fallido conserva original");
                check(storage.getMetadata().getTotalRecords() == 1, "rollback de contadores");
                Files.delete(meta);
            }
            String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
            Process child = new ProcessBuilder(java, "-cp", System.getProperty("java.class.path"), StorageRecoveryTest.class.getName(), root.toString()).inheritIO().start();
            check(child.waitFor(20, TimeUnit.SECONDS) && child.exitValue() == 17, "JVM hija termina durante mutacion");
            try (RafStorageEngine reopened = new RafStorageEngine(data.toFile(), meta.toFile())) {
                check(reopened.getMetadata().getTotalRecords() == 1 && reopened.getMetadata().getActiveRecords() == 1, "journal restaura conteos");
                check(!reopened.readAt(0).isDeleted(), "journal restaura bandera");
                check(!reopened.getMetadata().isIndexSynced(), "recuperacion invalida indices");
            }
            check(!Files.exists(root.resolve("policies.dat.wal")), "journal consumido");
            System.out.println("StorageRecoveryTest: OK");
        } finally {
            try (var paths = Files.walk(root)) { for (Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) Files.deleteIfExists(path); }
        }
    }
    private static void crash(Path root) throws Exception {
        Path data = root.resolve("policies.dat");
        RafStorageEngine storage = new RafStorageEngine(data.toFile(), root.resolve("meta.properties").toFile());
        new MutationJournal(data).prepare(storage.getFileSize(), 0);
        try (RandomAccessFile file = new RandomAccessFile(data.toFile(), "rw")) {
            file.seek(0); file.writeByte(1);
            file.seek(file.length()); file.write(new byte[]{0, 0}); file.getFD().sync();
        }
        Runtime.getRuntime().halt(17);
    }
    private static InsurancePolicy policy(long id) { return new InsurancePolicy(id, "12345678", "Persona", "Salud", "Lima", 1, "2026-01-01"); }
    private static void check(boolean value, String message) { if (!value) throw new AssertionError(message); }
}
