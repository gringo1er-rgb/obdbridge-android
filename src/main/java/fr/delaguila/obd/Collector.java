package fr.delaguila.obd;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/** Envoi HTTP du relevé vers le collecteur (the-beast ou relais Infomaniak). */
public final class Collector {

    public static final class Result {
        public final boolean ok;
        public final int code;
        public final String detail;
        Result(boolean ok, int code, String detail) {
            this.ok = ok; this.code = code; this.detail = detail;
        }
    }

    private Collector() {}

    public static Result post(String url, String token, JSONObject body) {
        HttpURLConnection c = null;
        try {
            byte[] payload = body.toString().getBytes(StandardCharsets.UTF_8);
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setRequestMethod("POST");
            c.setConnectTimeout(8000);
            c.setReadTimeout(10000);
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            c.setRequestProperty("User-Agent", "OBD-Bridge/1.0");
            if (token != null && !token.isEmpty()) c.setRequestProperty("X-OBD-Token", token);
            OutputStream os = c.getOutputStream();
            os.write(payload);
            os.flush();
            os.close();

            int code = c.getResponseCode();
            InputStream is = code < 400 ? c.getInputStream() : c.getErrorStream();
            String resp = read(is);
            int cap = Math.min(resp.length(), 140);
            String snippet = resp.substring(0, cap).replaceAll("\\s+", " ").trim();
            return new Result(code >= 200 && code < 300, code,
                    snippet.isEmpty() ? c.getResponseMessage() : snippet);
        } catch (Exception e) {
            return new Result(false, -1, e.getClass().getSimpleName() + ": " + e.getMessage());
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private static String read(InputStream is) {
        if (is == null) return "";
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[2048];
            int n;
            while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
            return new String(bos.toByteArray(), StandardCharsets.UTF_8);
        } catch (Exception e) { return ""; }
    }

    public static String describe(long ms) {
        return String.format(Locale.FRANCE, "%1$tH:%1$tM:%1$tS", ms);
    }
}
