package fr.delaguila.obd;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Locale;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Envoi HTTP du relevé vers n'importe quel collecteur.
 *
 * Quatre modes d'authentification, choisis dans les réglages :
 *   none   — aucun en-tête d'authentification
 *   basic  — Authorization: Basic base64(identifiant:mot de passe)
 *   hmac   — signature « generic V2 » de l'adaptateur webhook Hermes :
 *            X-Webhook-Signature-V2 = HMAC-SHA256 hex de "<timestamp>.<corps>"
 *            X-Webhook-Timestamp    = secondes Unix (le serveur refuse au-delà de ±300 s)
 *   token  — en-tête X-OBD-Token, pour le collecteur PHP d'origine
 *
 * Le corps est sérialisé UNE fois et signé tel quel : le moindre écart entre
 * l'octet signé et l'octet envoyé invalide la signature.
 */
public final class Collector {

    public static final String AUTH_NONE = "none";
    public static final String AUTH_BASIC = "basic";
    public static final String AUTH_HMAC = "hmac";
    public static final String AUTH_TOKEN = "token";

    /** Cible d'envoi, entièrement construite depuis les réglages — rien n'est câblé. */
    public static final class Target {
        public String url = "";
        public String auth = AUTH_NONE;
        public String user = "";
        public String pass = "";
        public String secret = "";
        public String token = "";

        public boolean usable() { return url != null && !url.isEmpty(); }
    }

    public static final class Result {
        public final boolean ok;
        public final int code;
        public final String detail;
        Result(boolean ok, int code, String detail) {
            this.ok = ok; this.code = code; this.detail = detail;
        }
    }

    private Collector() {}

    public static Result post(Target t, JSONObject body) {
        HttpURLConnection c = null;
        try {
            String json = body.toString();
            byte[] payload = json.getBytes(StandardCharsets.UTF_8);

            c = (HttpURLConnection) new URL(t.url).openConnection();
            c.setRequestMethod("POST");
            c.setConnectTimeout(8000);
            c.setReadTimeout(10000);
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            c.setRequestProperty("User-Agent", "OBD-Bridge/" + BuildConfig.VERSION_NAME);

            String extra = applyAuth(c, t, json);
            if (extra != null) return new Result(false, -1, extra);

            OutputStream os = c.getOutputStream();
            os.write(payload);
            os.flush();
            os.close();

            int code = c.getResponseCode();
            InputStream is = code < 400 ? c.getInputStream() : c.getErrorStream();
            String resp = read(is);
            String snippet = resp.substring(0, Math.min(resp.length(), 140))
                    .replaceAll("\\s+", " ").trim();
            return new Result(code >= 200 && code < 300, code,
                    snippet.isEmpty() ? String.valueOf(c.getResponseMessage()) : snippet);
        } catch (Exception e) {
            return new Result(false, -1, e.getClass().getSimpleName() + ": " + e.getMessage());
        } finally {
            if (c != null) c.disconnect();
        }
    }

    /** Pose les en-têtes d'authentification. Renvoie un message d'erreur, ou null. */
    private static String applyAuth(HttpURLConnection c, Target t, String json) {
        try {
            if (AUTH_BASIC.equals(t.auth)) {
                if (t.user.isEmpty()) return "identifiant vide pour l'authentification basique";
                String pair = t.user + ":" + t.pass;
                c.setRequestProperty("Authorization", "Basic " + Base64.getEncoder()
                        .encodeToString(pair.getBytes(StandardCharsets.UTF_8)));
            } else if (AUTH_HMAC.equals(t.auth)) {
                if (t.secret.isEmpty()) return "secret HMAC vide";
                String ts = String.valueOf(System.currentTimeMillis() / 1000L);
                c.setRequestProperty("X-Webhook-Timestamp", ts);
                c.setRequestProperty("X-Webhook-Signature-V2",
                        hmacSha256Hex(t.secret, ts + "." + json));
            } else if (AUTH_TOKEN.equals(t.auth)) {
                if (t.token.isEmpty()) return "jeton vide";
                c.setRequestProperty("X-OBD-Token", t.token);
            }
            return null;
        } catch (Exception e) {
            return "authentification " + t.auth + " impossible : " + e.getMessage();
        }
    }

    /** HMAC-SHA256 en hexadécimal minuscule, format attendu par l'adaptateur webhook. */
    public static String hmacSha256Hex(String secret, String message) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        byte[] raw = mac.doFinal(message.getBytes(StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder(raw.length * 2);
        for (byte b : raw) sb.append(String.format("%02x", b));
        return sb.toString();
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
