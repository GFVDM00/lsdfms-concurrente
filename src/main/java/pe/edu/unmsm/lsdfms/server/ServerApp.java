package pe.edu.unmsm.lsdfms.server;

import pe.edu.unmsm.lsdfms.index.ParallelIndexEngine;
import pe.edu.unmsm.lsdfms.pack.PackEngineAdapter;
import pe.edu.unmsm.lsdfms.storage.RafStorageEngine;

/** Bootstrap persistente: un error de disco falla el arranque, nunca cambia a memoria. */
public final class ServerApp {
    private ServerApp() {}
    public static void main(String[] args) {
        try {
            ServerSettings settings = ServerSettings.from(System.getenv());
            int port = Integer.parseInt(args.length == 0 ? System.getenv().getOrDefault("LSDFMS_PORT", "8080") : args[0]);
            RafStorageEngine storage = new RafStorageEngine(
                    settings.dataDirectory().resolve("policies_data.dat").toFile(),
                    settings.dataDirectory().resolve("metadata.properties").toFile());
            NativeHttpServer server = new NativeHttpServer(port, storage, settings.queueCapacity(), settings);
            server.setIndexEngine(new ParallelIndexEngine(settings.dataDirectory(), settings.indexThreads(),
                    settings.indexMemoryMb() * 1024 * 1024));
            server.setPackEngine(new PackEngineAdapter());
            try { server.start(); }
            catch (Exception failure) { storage.close(); throw failure; }
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                server.stop(1);
                try { storage.close(); }
                catch (Exception e) { System.err.println("Error cerrando almacenamiento: " + e.getMessage()); }
            }, "LSDFMS-Shutdown"));
            System.out.println("LSDFMS: http://localhost:" + port + "/ | datos: " + settings.dataDirectory());
        } catch (Exception e) {
            System.err.println("LSDFMS no pudo iniciar: " + e.getMessage());
            System.exit(1);
        }
    }
}
