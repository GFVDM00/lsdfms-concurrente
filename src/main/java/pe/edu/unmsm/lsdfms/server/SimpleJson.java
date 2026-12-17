package pe.edu.unmsm.lsdfms.server;

import pe.edu.unmsm.lsdfms.model.InsurancePolicy;
import pe.edu.unmsm.lsdfms.storage.Metadata;

import java.util.HashMap;
import java.util.Map;

/**
 * Utilidad ligera para serializar y deserializar JSON usando unicamente Java estandar.
 * Cumple con RNF-01 (prohibido librerias externas como Gson o Jackson).
 */
public final class SimpleJson {

    private SimpleJson() {}

    /**
     * Parsea un objeto JSON simple plano (clave-valor) a un Map<String, String>.
     */
    public static Map<String, String> parseFlatJson(String json) {
        return new FlatParser(json).parse();
    }

    private static final class FlatParser {
        private final String text;
        private int position;
        FlatParser(String text) { this.text = java.util.Objects.requireNonNull(text, "JSON requerido"); }
        private void space() { while (position < text.length() && " \r\n\t".indexOf(text.charAt(position)) >= 0) position++; }
        private boolean take(char c) { space(); if (position < text.length() && text.charAt(position) == c) { position++; return true; } return false; }
        private void expect(char c) { if (!take(c)) throw new IllegalArgumentException("JSON invalido en posicion " + position); }
        Map<String, String> parse() {
            Map<String, String> result = new HashMap<>();
            expect('{');
            if (!take('}')) {
                do {
                    String key = string(); expect(':'); space();
                    String value;
                    if (position < text.length() && text.charAt(position) == '"') value = string();
                    else {
                        int start = position;
                        while (position < text.length() && ",} \r\n\t".indexOf(text.charAt(position)) < 0) position++;
                        value = text.substring(start, position);
                        if (!value.matches("-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?|true|false|null")) throw new IllegalArgumentException("Valor JSON invalido");
                    }
                    if (result.putIfAbsent(key, value) != null) throw new IllegalArgumentException("Campo duplicado: " + key);
                } while (take(','));
                expect('}');
            }
            space();
            if (position != text.length()) throw new IllegalArgumentException("Contenido despues del objeto JSON");
            return result;
        }
        private String string() {
            expect('"'); StringBuilder out = new StringBuilder();
            while (position < text.length()) {
                char c = text.charAt(position++);
                if (c == '"') return out.toString();
                if (c < 32) throw new IllegalArgumentException("Caracter de control en JSON");
                if (c != '\\') { out.append(c); continue; }
                if (position == text.length()) break;
                char escaped = text.charAt(position++);
                switch (escaped) {
                    case '"', '\\', '/' -> out.append(escaped);
                    case 'b' -> out.append('\b'); case 'f' -> out.append('\f');
                    case 'n' -> out.append('\n'); case 'r' -> out.append('\r'); case 't' -> out.append('\t');
                    case 'u' -> {
                        if (position + 4 > text.length()) throw new IllegalArgumentException("Escape Unicode incompleto");
                        try { out.append((char) Integer.parseInt(text.substring(position, position + 4), 16)); }
                        catch (NumberFormatException e) { throw new IllegalArgumentException("Escape Unicode invalido"); }
                        position += 4;
                    }
                    default -> throw new IllegalArgumentException("Escape JSON invalido");
                }
            }
            throw new IllegalArgumentException("Texto JSON sin cierre");
        }
    }

    /**
     * Reconstruye una InsurancePolicy a partir de un JSON plano.
     */
    public static InsurancePolicy parsePolicy(String json) {
        Map<String, String> map = parseFlatJson(json);
        for (String field : new String[]{"id", "dni", "titular", "tipoSeguro", "departamento", "prima", "fechaEmision"}) {
            if (!map.containsKey(field) || map.get(field).isBlank() || map.get(field).equals("null")) throw new IllegalArgumentException("Campo requerido: " + field);
        }
        long id = Long.parseLong(map.get("id"));
        String dni = map.get("dni");
        String titular = map.get("titular");
        String tipoSeguro = map.get("tipoSeguro");
        String departamento = map.get("departamento");
        double prima = Double.parseDouble(map.get("prima"));
        String fechaEmision = map.get("fechaEmision");

        return new InsurancePolicy(id, dni, titular, tipoSeguro, departamento, prima, fechaEmision);
    }

    public static String policyToJson(InsurancePolicy p, long offset) {
        if (p == null) return "null";
        return "{" +
                "\"id\":" + p.getId() + "," +
                "\"dni\":\"" + escape(p.getDni()) + "\"," +
                "\"titular\":\"" + escape(p.getTitular()) + "\"," +
                "\"tipoSeguro\":\"" + escape(p.getTipoSeguro()) + "\"," +
                "\"departamento\":\"" + escape(p.getDepartamento()) + "\"," +
                "\"prima\":" + p.getPrima() + "," +
                "\"fechaEmision\":\"" + escape(p.getFechaEmision()) + "\"," +
                "\"deleted\":" + p.isDeleted() + "," +
                "\"offset\":" + offset +
                "}";
    }

    public static String metadataToJson(Metadata m, int currentQueueSize) {
        if (m == null) return "{}";
        return "{" +
                "\"activeDataFile\":\"" + escape(m.getActiveDataFile()) + "\"," +
                "\"totalRecords\":" + m.getTotalRecords() + "," +
                "\"activeRecords\":" + m.getActiveRecords() + "," +
                "\"deletedRecords\":" + m.getDeletedRecords() + "," +
                "\"lastOffset\":" + m.getLastOffset() + "," +
                "\"isIndexSynced\":" + m.isIndexSynced() + "," +
                "\"lastCompactedAt\":" + m.getLastCompactedAt() + "," +
                "\"lastIndexedAt\":" + m.getLastIndexedAt() + "," +
                "\"currentQueueSize\":" + currentQueueSize +
                "}";
    }

    public static String responseMessage(boolean success, String message, long offset) {
        return "{" +
                "\"success\":" + success + "," +
                "\"message\":\"" + escape(message) + "\"," +
                "\"offset\":" + offset +
                "}";
    }

    public static String escape(String s) {
        if (s == null) return "";
        StringBuilder out = new StringBuilder();
        for (char c : s.toCharArray()) {
            switch (c) {
                case '\\' -> out.append("\\\\");
                case '"' -> out.append("\\\"");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> { if (c < 32) out.append(String.format("\\u%04x", (int) c)); else out.append(c); }
            }
        }
        return out.toString();
    }
}
