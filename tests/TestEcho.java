import fr.delaguila.obd.*;
import java.util.*;

/** Vérifie stripEcho() et le décodage DTC strict contre android.jar (classes chargées, méthode statique pure). */
public class TestEcho {
    static int fails = 0;
    static void eq(String what, Object got, Object want) {
        boolean ok = Objects.equals(String.valueOf(got), String.valueOf(want));
        System.out.printf("%-52s %-8s got=[%s] want=[%s]%n", what, ok ? "OK" : "ÉCHEC", got, want);
        if (!ok) fails++;
    }

    public static void main(String[] a) {
        System.out.println("— Retrait de l'écho de commande (V-LINK, ATE0 ignoré) —");
        eq("03 avec écho", Elm327.stripEcho("03", "03 43 00 43"), "43 00 43");
        eq("07 avec écho", Elm327.stripEcho("07", "07 47 00 47"), "47 00 47");
        eq("0A avec écho", Elm327.stripEcho("0A", "0A 4A 00 4A"), "4A 00 4A");
        eq("06 01 avec écho", Elm327.stripEcho("06 01", "06 01 46 01 01"), "46 01 01");
        eq("010C avec écho", Elm327.stripEcho("010C", "010C 41 0C 1A E4"), "41 0C 1A E4");
        eq("ATZ avec écho", Elm327.stripEcho("ATZ", "ATZ 1.5 EC0"), "1.5 EC0");
        eq("sans écho : rien ne bouge", Elm327.stripEcho("03", "43 00 43"), "43 00 43");
        eq("sans écho mode 01", Elm327.stripEcho("010C", "41 0C 1A E4"), "41 0C 1A E4");
        eq("réponse identique à la commande", Elm327.stripEcho("04", "04"), "04");
        eq("vide", Elm327.stripEcho("03", ""), "");

        System.out.println("— Décodage DTC avec octet de réponse exigé —");
        // après retrait de l'écho, la réponse réelle du V-LINK
        eq("03 → un seul défaut", Dtc.decode("43 00 43", 0x43), "[P0043]");
        eq("07", Dtc.decode("47 00 43", 0x47), "[P0043]");
        eq("0A", Dtc.decode("4A 00 43", 0x4A), "[P0043]");
        eq("mauvais octet de réponse → vide", Dtc.decode("43 00 43", 0x47), "[]");
        eq("deux défauts", Dtc.decode("43 00 43 03 43", 0x43), "[P0043, P0343]");
        eq("réponse vide", Dtc.decode("43", 0x43), "[]");
        eq("NO DATA", Dtc.decode("NO DATA", 0x43), "[]");

        System.out.println("— Brut réel du V-LINK (1.3) —");
        eq("fromBytes 00 43", Dtc.fromBytes(0x00, 0x43), "P0043");
        eq("fromBytes 03 43", Dtc.fromBytes(0x03, 0x43), "P0343");
        eq("fromBytes 0A 4A", Dtc.fromBytes(0x0A, 0x4A), "P0A4A");
        eq("03 brut réel → P0043", Dtc.decode("43 00 43 00", 0x43), "[P0043]");
        eq("07 brut réel → P0047 (non fiable)", Dtc.decode("47 00 47 00", 0x47), "[P0047]");
        eq("0A brut réel → P004A (non fiable)", Dtc.decode("4A 00 4A 00", 0x4A), "[P004A]");
        eq("03 avec deux défauts", Dtc.decode("43 00 43 01 18", 0x43), "[P0043, P0118]");

        System.out.println(fails == 0 ? "\nTOUS LES TESTS PASSENT" : "\n" + fails + " ÉCHEC(S)");
        System.exit(fails == 0 ? 0 : 1);
    }
}