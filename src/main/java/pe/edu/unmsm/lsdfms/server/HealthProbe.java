package pe.edu.unmsm.lsdfms.server;

import java.net.*;

/** Healthcheck sin curl ni paquetes adicionales en la imagen JRE. */
public final class HealthProbe {
    private HealthProbe() {}
    public static void main(String[] args) {
        try {
            int port = Integer.parseInt(System.getenv().getOrDefault("LSDFMS_PORT", "8080"));
            HttpURLConnection connection = (HttpURLConnection) URI.create("http://127.0.0.1:" + port + "/api/health").toURL().openConnection();
            connection.setConnectTimeout(2000); connection.setReadTimeout(2000);
            int code = connection.getResponseCode(); connection.disconnect();
            System.exit(code == 200 ? 0 : 1);
        } catch (Exception e) { System.exit(1); }
    }
}
