package fr.delaguila.obd;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Dictionnaire des PID OBD2 mode 01 + décodage A/B (SAE J1979).
 * Chaque entrée porte le PID, un nom de machine lisible pour le serveur,
 * l'unité et la formule de décodage.
 */
public final class Pid {

    public static final class Def {
        public final int pid;
        public final String key;
        public final String label;
        public final String unit;
        public final int decimals;
        /** bit de la réponse 0100 : 0 = PID<=0x20, 1 = 0x21..0x40, 2 = 0x41..0x60, 3 = 0x61..0x80 */
        public final int range;
        public final int bit;

        Def(int pid, String key, String label, String unit, int decimals, int range, int bit) {
            this.pid = pid; this.key = key; this.label = label; this.unit = unit;
            this.decimals = decimals; this.range = range; this.bit = bit;
        }

        public String hex() { return String.format(Locale.US, "01%02X", pid); }
    }

    /** Table complète : ce qui est réellement utile sur une voiture thermique/diesel courante. */
    public static final Def[] ALL = {
        new Def(0x01, "dtc_count",      "Codes défauts",      "",   0, 0, 1),
        new Def(0x04, "engine_load",    "Charge moteur",      "%",  0, 0, 3),
        new Def(0x05, "coolant",        "Liquide refroid.",  "°C", 0, 0, 4),
        new Def(0x06, "trim_short_1",   "Mixage court B1",    "%",  1, 0, 5),
        new Def(0x07, "trim_long_1",    "Mixage long B1",     "%",  1, 0, 6),
        new Def(0x0A, "fuel_pressure",  "Pression carburant","kPa",0, 0, 9),
        new Def(0x0B, "manifold_press", "Collecteur",         "kPa",0, 0, 10),
        new Def(0x0C, "rpm",            "Régime",             "tr/min", 0, 0, 11),
        new Def(0x0D, "speed",          "Vitesse",            "km/h",  0, 0, 12),
        new Def(0x0E, "timing",         "Avance allumage",    "°",   1, 0, 13),
        new Def(0x0F, "intake_temp",    "Air admission",      "°C",  0, 0, 14),
        new Def(0x10, "maf",            "Débit d'air (MAF)", "g/s", 1, 0, 15),
        new Def(0x11, "throttle",       "Pédale d'accél.",    "%",   0, 0, 16),
        new Def(0x1F, "runtime",        "Tps depuis dém.",    "s",   0, 1, 6),
        new Def(0x21, "dist_clear",     "Dist. depuis effac.","km", 0, 1, 7),
        new Def(0x23, "rail_pressure",  "Pression rampe",     "kPa", 0, 1, 9),
        new Def(0x2C, "egr",            "EGR",                "%",   0, 1, 12),
        new Def(0x2F, "fuel_level",     "Carburant",          "%",   0, 1, 15),
        new Def(0x31, "dist_mil",       "Distance voyant",    "km",  0, 2, 0),
        new Def(0x33, "baro",           "Pression atmos.",    "kPa", 1, 2, 2),
        new Def(0x34, "egt_b1s1",       "Gaz échapp. B1S1",   "°C",  0, 2, 3),
        new Def(0x3C, "oil_temp_b",     "Temp. huile",        "°C",  0, 2, 11),
        new Def(0x41, "cat_b1c1",       "Catalyseur B1C1",    "°C",  0, 3, 0),
        new Def(0x42, "module_voltage", "Tension calculateur","V",   2, 3, 1),
        new Def(0x45, "manifold_abs",   "Collecteur absolu",  "kPa", 0, 3, 4),
        new Def(0x46, "throttle_abs",   "Papillon absolu",    "%",   0, 3, 5),
        new Def(0x47, "pedal_abs",      "Pédale absolue",     "%",   0, 3, 6),
        new Def(0x4C, "egt",            "Temp. gaz échapp.",  "°C",  0, 3, 11),
        new Def(0x51, "fuel_rate",      "Conso",              "L/h", 1, 4, 0),
        new Def(0x5C, "egr_error",      "Erreur EGR",         "%",   0, 4, 11),
        new Def(0x62, "torque",         "Couple",             "%",   0, 5, 1),
        new Def(0x65, "idle_time",      "Ralenti",            "s",   0, 5, 4),
        new Def(0x66, "oil_temp",       "Temp. huile",        "°C",  0, 5, 5),
        new Def(0x6D, "rail_abs",       "Rampe absolue",      "MPa", 0, 6, 12),
        new Def(0x6E, "ac_command",     "Clim (commandée)",   "%",   0, 6, 13),
    };

    /** Tension batterie : ce n'est pas un PID OBD2, mais l'ELM327 répond au PID 0x42 (module voltage)
     *  et surtout à 0x10… On interroge à part la tension système via AT (voir ObdService). */
    public static final Def VOLTS = new Def(0x42, "voltage", "Tension batterie", "V", 2, 3, 1);

    /** Les PID qu'on affiche en priorité sur le tableau de bord, dans cet ordre. */
    public static final String[] PRIMARY = {
        "speed", "rpm", "coolant", "voltage", "fuel_level", "intake_temp",
        "throttle", "engine_load", "oil_temp", "maf", "fuel_rate", "torque"
    };

    private Pid() {}

    public static Def byKey(String key) {
        for (Def d : ALL) if (d.key.equals(key)) return d;
        if ("voltage".equals(key)) return VOLTS;
        return null;
    }

    public static Def byPid(int pid) {
        for (Def d : ALL) if (d.pid == pid) return d;
        return null;
    }

    /** Décode la réponse d'un PID. bytes = les octets APRÈS l'octet de réponse (0x41). */
    public static Double decode(int pid, int[] bytes) {
        if (bytes.length == 0) return null;
        int a = bytes[0] & 0xFF;
        int b = bytes.length > 1 ? bytes[1] & 0xFF : 0;
        int c = bytes.length > 2 ? bytes[2] & 0xFF : 0;
        int d = bytes.length > 3 ? bytes[3] & 0xFF : 0;
        switch (pid) {
            case 0x01: return (double) (b & 0x1F);                 // nb de DTC
            case 0x04: return a * 100.0 / 255.0;
            case 0x05: case 0x0F: case 0x34: case 0x3C:
            case 0x41: case 0x66: return (double) (a - 40);
            case 0x06: case 0x07: case 0x08: case 0x09:
            case 0x5C: return a / 1.28 - 100.0;
            case 0x0A: return a * 10.0;
            case 0x0B: case 0x33: return (double) a;               // 0x33 = kPa*0.2? -> voir plus bas
            case 0x0C: return (256.0 * a + b) / 4.0;
            case 0x0D: return (double) a;
            case 0x0E: return a / 2.0 - 14.0;
            case 0x10: return (256.0 * a + b) / 100.0;
            case 0x11: case 0x2F: case 0x46: case 0x47:
            case 0x2C: case 0x6E: return a * 100.0 / 255.0;
            case 0x1F: case 0x21: case 0x31: case 0x65: return (double) (256 * a + b);
            case 0x23: return (256.0 * a + b) * 10.0;
            case 0x42: return a / 4.0;
            case 0x45: return (256.0 * a + b) / 10.0;
            case 0x4C: return (256.0 * a + b) / 4.0 - 40.0;
            case 0x51: return (256.0 * a + b) / 20.0;
            case 0x62: return (double) (a - 125);
            case 0x6D: return (256.0 * a + b) / 10.0;
            default: return (double) a;
        }
    }

    /** Formate une valeur pour affichage et JSON. */
    public static String fmt(Def d, double v) {
        return String.format(Locale.US, "%." + d.decimals + "f", v);
    }

    /**
     * Le masque 0100 renvoie 1 octet par groupe de 8 PID, bit de poids fort en premier :
     * octet (pid-1)/8, bit 7-((pid-1)%8).  Un PID au-delà de l'octet renvoyé n'est
     * déclaré que si le calculateur a renvoyé un masque court (incomplet).
     */
    public static boolean isSupported(Def d, int[] mask) {
        int idx = (d.pid - 1) / 8;
        int bit = 7 - ((d.pid - 1) % 8);
        if (idx >= mask.length) return mask.length < 4;
        return (mask[idx] & (1 << bit)) != 0;
    }

    /** Filtre la table ALL selon le masque 0100 (mask = octets APRÈS 0x40 0x00). */
    public static List<Def> supported(int[] mask) {
        List<Def> out = new ArrayList<>();
        for (Def d : ALL) if (isSupported(d, mask)) out.add(d);
        out.add(VOLTS);
        return out;
    }
}
