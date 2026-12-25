import fr.delaguila.obd.*;
import org.json.JSONObject;
import java.util.*;

public class Test {
    static int fails = 0;

    static void near(String what, double got, double want) {
        boolean ok = Math.abs(got - want) < 0.01;
        System.out.printf("%-42s %-8s (got %.2f, want %.2f)%n", what, ok ? "OK" : "ÉCHEC", got, want);
        if (!ok) fails++;
    }
    static void eq(String what, Object got, Object want) {
        boolean ok = Objects.equals(String.valueOf(got), String.valueOf(want));
        System.out.printf("%-42s %-8s (got %s, want %s)%n", what, ok ? "OK" : "ÉCHEC", got, want);
        if (!ok) fails++;
    }

    static Collector.Target cible(String url, String token) {
        Collector.Target t = new Collector.Target();
        t.url = url; t.auth = Collector.AUTH_TOKEN; t.token = token;
        return t;
    }

    public static void main(String[] a) throws Exception {
        String url = a[0], token = a[1];

        System.out.println("— Décodage SAE J1979 —");
        near("Régime 0x1A,0xE4", Pid.decode(0x0C, new int[]{0x1A, 0xE4}), 1721.0);
        near("Vitesse 0x34",     Pid.decode(0x0D, new int[]{0x34}), 52.0);
        near("Eau 0x81 (-40)",   Pid.decode(0x05, new int[]{0x81}), 89.0);
        near("Tension 0x37 /4",  Pid.decode(0x42, new int[]{0x37}), 13.75);
        near("Carburant 0x80",   Pid.decode(0x2F, new int[]{0x80}), 50.196);
        near("Avance 0x50",      Pid.decode(0x0E, new int[]{0x50}), 26.0);
        near("Charge 0x66",      Pid.decode(0x04, new int[]{0x66}), 40.0);
        near("Conso 0x03,0xE8",  Pid.decode(0x51, new int[]{0x03, 0xE8}), 50.0);
        near("Nb défauts 0x02",  Pid.decode(0x01, new int[]{0x00, 0x02}), 2.0);

        System.out.println("— Codes défaut —");
        eq("03 04 20 01 18", Dtc.decode("43 04 20 01 18"), "[P0420, P0118]");
        eq("03 vide",         Dtc.decode("43 00 00"),       "[]");
        eq("03 NO DATA",      Dtc.decode("NO DATA"),        "[]");
        eq("C1123 lettre C",  Dtc.decode("43 51 23"),       "[C1123]");
        eq("U0123 lettre U",  Dtc.decode("43 C1 23"),       "[U0123]");

        System.out.println("— Masque 0100 —");
        // octet 1 = PIDs 0x09..0x10 : 0x3F = 0b00111111 -> 0x09..0x0E supportés
        List<Pid.Def> sup = Pid.supported(new int[]{0xBE, 0x3F, 0x00, 0x00});
        List<String> keys = new ArrayList<>();
        for (Pid.Def d : sup) keys.add(d.key);
        System.out.println("  " + sup.size() + " PID retenus : " + keys);
        eq("rpm présent", keys.contains("rpm"), true);
        eq("speed présent", keys.contains("speed"), true);
        eq("egr 0x2C hors masque", keys.contains("egr"), false);
        eq("throttle 0x11 hors masque", keys.contains("throttle"), false);
        eq("coolant 0x05 présent", keys.contains("coolant"), true);

        System.out.println("— Modes 07 / 0A (pending / permanents) —");
        eq("07 → 47 04 20", Dtc.decode("47 04 20"), "[P0420]");
        eq("0A → 4A 00 43", Dtc.decode("4A 00 43"), "[P0043]");
        eq("0A vide", Dtc.decode("4A 00 00"), "[]");

        System.out.println("— Masque réel du terrain (V-LINK, réponse 0x40) —");
        // réponse capturée sur la voiture : 40 00 BE 3F 41 A5
        int[] resp = {0x40, 0x00, 0xBE, 0x3F, 0x41, 0xA5};
        eq("premier octet = 0x40", resp[0], 0x40);
        int[] m2 = Arrays.copyOfRange(resp, 2, resp.length);
        List<Pid.Def> real = Pid.supported(m2);
        List<String> rk = new ArrayList<>();
        for (Pid.Def d : real) rk.add(d.key);
        System.out.println("  " + real.size() + " PID : " + rk);
        eq("rpm 0x0C", rk.contains("rpm"), true);
        eq("speed 0x0D", rk.contains("speed"), true);
        eq("coolant 0x05", rk.contains("coolant"), true);
        eq("intake_temp 0x0F", rk.contains("intake_temp"), true);
        eq("egt 0x4C exclu", rk.contains("egt"), false);
        eq("oil_temp_b 0x3C exclu", rk.contains("oil_temp_b"), false);
        eq("manifold_abs 0x45 exclu", rk.contains("manifold_abs"), false);
        eq("cat_b1c1 0x41 exclu", rk.contains("cat_b1c1"), false);

        System.out.println("— Envoi HTTP réel —");
        Map<String, Double> items = new LinkedHashMap<>();
        items.put("speed", 52.0); items.put("rpm", 1721.0);
        items.put("coolant", 89.0); items.put("voltage", 13.75);
        JSONObject body = new JSONObject();
        body.put("device", "jvm-test"); body.put("app", "OBD-Bridge");
        body.put("ts", System.currentTimeMillis() / 1000L);
        body.put("transport", "CLASSIC"); body.put("state", "ready");
        body.put("items", items); body.put("dtcs", Arrays.asList("P0420"));

        Collector.Target t = cible(url, token);
        Collector.Result r = Collector.post(t, body);
        System.out.println("  bon jeton  → " + r.ok + " HTTP " + r.code + " · " + r.detail);
        eq("POST autorisé", r.ok, true);

        Collector.Result bad = Collector.post(cible(url, "mauvais-jeton"), body);
        System.out.println("  mauvais jeton → " + bad.ok + " HTTP " + bad.code + " · " + bad.detail);
        eq("POST refusé", bad.code, 403);

        Collector.Result dead = Collector.post(cible("http://127.0.0.1:1/ingest", token), body);
        System.out.println("  mort       → " + dead.ok + " HTTP " + dead.code + " · " + dead.detail);
        eq("erreur réseau tracée", dead.ok, false);

        System.out.println(fails == 0 ? "\nTOUS LES TESTS PASSENT" : "\n" + fails + " ÉCHEC(S)");
        System.exit(fails == 0 ? 0 : 1);
    }
}