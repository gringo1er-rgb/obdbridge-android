package org.json;

import java.util.LinkedHashMap;
import java.util.Map;

/** Bouchon minimal pour tester Collector.java sur JVM hôte (Android fournit le vrai). */
public class JSONObject {
    private final Map<String, Object> m = new LinkedHashMap<>();
    public JSONObject() {}
    public JSONObject(Map<String, ?> src) { m.putAll(src); }
    public JSONObject put(String k, Object v) { m.put(k, v); return this; }
    @Override public String toString() {
        StringBuilder sb = new StringBuilder("{");
        boolean first = true;
        for (Map.Entry<String, Object> e : m.entrySet()) {
            if (!first) sb.append(',');
            first = false;
            sb.append('"').append(e.getKey()).append("\":").append(enc(e.getValue()));
        }
        return sb.append('}').toString();
    }
    static String enc(Object v) {
        if (v == null) return "null";
        if (v instanceof Number || v instanceof Boolean) return v.toString();
        if (v instanceof JSONArray) return v.toString();
        if (v instanceof JSONObject) return v.toString();
        if (v instanceof Map) return new JSONObject((Map<String, ?>) v).toString();
        if (v instanceof Iterable) {
            JSONArray a = new JSONArray();
            for (Object o : (Iterable<?>) v) a.put(o);
            return a.toString();
        }
        String s = v.toString().replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n");
        return '"' + s + '"';
    }
}
