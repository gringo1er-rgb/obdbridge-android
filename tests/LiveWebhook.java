import fr.delaguila.obd.Collector;
import org.json.JSONObject;

/**
 * Bout-en-bout : le code d'envoi RÉEL de l'application contre le serveur webhook
 * vivant de cette installation Hermes. Attendu : 404 avec un mauvais secret
 * (l'adaptateur ne distingue pas signature invalide de route inconnue),
 * 200 avec le bon.
 */
public class LiveWebhook {
    public static void main(String[] a) throws Exception {
        String url = a[0], secret = a[1];

        JSONObject items = new JSONObject();
        items.put("speed", 0); items.put("rpm", 686); items.put("coolant", 97);
        items.put("voltage", 13.6); items.put("intake_temp", 27);
        items.put("engine_load", 18.4); items.put("timing", 51.5);
        JSONObject body = new JSONObject();
        body.put("app", "OBD-Bridge"); body.put("version", "1.6");
        body.put("device", "Pixel 9 Pro"); body.put("obd", "V-LINK");
        body.put("transport", "CLASSIC"); body.put("state", "ready");
        body.put("ts", System.currentTimeMillis() / 1000L);
        body.put("items", items);
        body.put("dtcs", new org.json.JSONArray().put("P0043"));
        body.put("mil_on", false); body.put("mil_count", 0);

        Collector.Target mauvais = new Collector.Target();
        mauvais.url = url; mauvais.auth = Collector.AUTH_HMAC; mauvais.secret = "mauvais-secret";
        Collector.Result r1 = Collector.post(mauvais, body);
        System.out.println("mauvais secret → HTTP " + r1.code + " · " + r1.detail);
        System.out.println(r1.code == 404 ? "  OK : rejeté comme une route inconnue"
                                          : "  ÉCHEC : attendu 404");

        Collector.Target bon = new Collector.Target();
        bon.url = url; bon.auth = Collector.AUTH_HMAC; bon.secret = secret;
        Collector.Result r2 = Collector.post(bon, body);
        System.out.println("bon secret     → HTTP " + r2.code + " · " + r2.detail);
        // 202 Accepted = course d'agent mise en file ; 200 = livraison synchrone (deliver_only)
        boolean ok2 = r2.code >= 200 && r2.code < 300;
        System.out.println(ok2 ? "  OK : signature acceptée par Hermes" : "  ÉCHEC : 2xx attendu");

        System.exit((r1.code == 404 && ok2) ? 0 : 1);
    }
}