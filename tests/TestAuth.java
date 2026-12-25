import fr.delaguila.obd.Collector;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

/**
 * Vérifie les en-têtes d'authentification, d'abord contre des valeurs de
 * référence calculées en Python (donc pas une tautologie), puis contre un faux
 * collecteur qui réimplémente indépendamment chaque schéma — dont le
 * « generic V2 » de l'adaptateur webhook Hermes.
 */
public class TestAuth {
    static int fails = 0;

    static void eq(String what, Object got, Object want) {
        boolean ok = String.valueOf(got).equals(String.valueOf(want));
        System.out.printf("%-56s %-7s %s%n", what, ok ? "OK" : "ÉCHEC",
                ok ? "" : "got=" + got + " want=" + want);
        if (!ok) fails++;
    }

    static Collector.Target cible(String url, String auth, String user, String pass,
                                  String secret, String token) {
        Collector.Target t = new Collector.Target();
        t.url = url; t.auth = auth; t.user = user; t.pass = pass;
        t.secret = secret; t.token = token;
        return t;
    }

    static JSONObject corps() {
        JSONObject o = new JSONObject();
        o.put("app", "OBD-Bridge"); o.put("version", "test");
        o.put("ts", 1700000000L);
        JSONObject it = new JSONObject();
        it.put("speed", 78); it.put("rpm", 2145); it.put("coolant", 92.0);
        o.put("items", it);
        return o;
    }

    public static void main(String[] a) throws Exception {
        String base = a[0], secret = a[1], message = a[2], attendu = a[3];
        String tok = a[4], user = a[5], pass = a[6];

        System.out.println("— calculs de référence —");
        eq("HMAC-SHA256 hex == référence python",
                Collector.hmacSha256Hex(secret, message), attendu);
        eq("Basic base64(id:mdp)", "Basic " + Base64.getEncoder().encodeToString(
                (user + ":" + pass).getBytes(StandardCharsets.UTF_8)),
                "Basic " + Base64.getEncoder().encodeToString(
                        "herve:mot-de-passe-test".getBytes(StandardCharsets.UTF_8)));
        eq("hex minuscules, 64 caractères",
                Collector.hmacSha256Hex("k", "m").matches("[0-9a-f]{64}"), true);
        eq("signature liée à l'horodatage",
                Collector.hmacSha256Hex(secret, "1700000000.x")
                        .equals(Collector.hmacSha256Hex(secret, "1700000001.x")), false);
        eq("signature liée au corps exact",
                Collector.hmacSha256Hex(secret, "1700000000.{\"a\":1}")
                        .equals(Collector.hmacSha256Hex(secret, "1700000000.{\"a\":2}")), false);

        System.out.println("— aller-retour contre le faux collecteur —");
        Collector.Result r1 = Collector.post(
                cible(base + "/token", Collector.AUTH_TOKEN, "", "", "", tok), corps());
        eq("mode jeton accepté", r1.ok && r1.code == 200, true);
        eq("mode jeton refusé si faux", Collector.post(
                cible(base + "/token", Collector.AUTH_TOKEN, "", "", "", "mauvais"),
                corps()).code, 403);

        eq("mode basique (identifiant + mot de passe) accepté", Collector.post(
                cible(base + "/basic", Collector.AUTH_BASIC, user, pass, "", ""),
                corps()).code, 200);
        eq("mode basique refusé si mot de passe erroné", Collector.post(
                cible(base + "/basic", Collector.AUTH_BASIC, user, "faux", "", ""),
                corps()).code, 403);

        eq("signature Hermes V2 acceptée", Collector.post(
                cible(base + "/hmac", Collector.AUTH_HMAC, "", "", secret, ""),
                corps()).code, 200);
        eq("signature refusée si secret différent", Collector.post(
                cible(base + "/hmac", Collector.AUTH_HMAC, "", "", "autre-secret", ""),
                corps()).code, 404);

        eq("route inconnue renvoie l'erreur du serveur", Collector.post(
                cible(base + "/none", Collector.AUTH_NONE, "", "", "", ""), corps()).code, 404);

        Collector.Target vide = cible("", Collector.AUTH_HMAC, "", "", secret, "");
        eq("URL vide = cible inutilisable", vide.usable(), false);
        eq("aucun envoi sur cible sans URL", Collector.post(vide, corps()).code, -1);

        System.out.println(fails == 0 ? "\nTOUS LES TESTS PASSENT" : "\n" + fails + " ÉCHEC(S)");
        System.exit(fails == 0 ? 0 : 1);
    }
}
