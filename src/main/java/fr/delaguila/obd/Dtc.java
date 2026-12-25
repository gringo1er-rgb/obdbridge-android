package fr.delaguila.obd;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Décodage des codes défaut SAE J2012 (P/C/B/U + 4 chiffres). */
public final class Dtc {

    private Dtc() {}

    /**
     * Prend la réponse textuelle du mode 03, ex. « 43 B4 C1 7D 6F »
     * et renvoie [P0420, P07D6 ...]. Les octets après 0x43 vont par paires.
     */
        /** Une paire d'octets SAE J2012 → « P0043 ». */
    public static String fromBytes(int hi, int lo) {
        char letter;
        switch ((hi >> 6) & 3) {
            case 0: letter = 'P'; break;
            case 1: letter = 'C'; break;
            case 2: letter = 'B'; break;
            default: letter = 'U'; break;
        }
        int digit1 = (hi >> 4) & 3;
        int rest = ((hi & 0x0F) << 8) | lo;
        return String.format(Locale.US, "%c%d%03X", letter, digit1, rest);
    }

    /**
     * Un clone qui n'implémente pas le mode recopie son propre en-tête dans la
     * charge utile : la liste décodée porte alors le numéro de mode en poids
     * faible (P0747 en 07, P0A4A en 0A) et change d'un mode à l'autre alors
     * qu'un même défaut doit se coder identiquement. On ne filtre pas ici :
     * le service compare les listes au mode 03 et déclare le mode non fiable.
     */
    public static List<String> decode(String resp) { return decode(resp, -1); }

    /** decode() en exigeant l'octet de réponse (0x43 mode 03, 0x47 mode 07, 0x4A mode 0A). */
    public static List<String> decode(String resp, int expect) {
        List<String> out = new ArrayList<>();
        if (resp == null) return out;
        String s = resp.toUpperCase(Locale.US).replaceAll("\\s+", " ").trim();
        if (s.isEmpty() || s.contains("NO DATA") || s.contains("BUSY")) return out;

        String[] tok = s.split(" ");
        List<Integer> bytes = new ArrayList<>();
        for (String t : tok) {
            if (t.length() != 2) continue;
            try { bytes.add(Integer.parseInt(t, 16)); } catch (NumberFormatException ignored) {}
        }
        // octet de réponse : 0x43 (mode 03), 0x47 (mode 07), 0x4A (mode 0A)
        int start = 0;
        if (!bytes.isEmpty()) {
            if (expect >= 0) { if (bytes.get(0) == expect) start = 1; else return out; }
            else if ((bytes.get(0) & 0xC0) == 0x40) start = 1;
        }

        for (int i = start + 1; i < bytes.size(); i += 2) {
            int hi = bytes.get(i - 1);
            int lo = bytes.get(i);
            if (hi == 0x00 && lo == 0x00) continue;
            out.add(fromBytes(hi, lo));
        }
        return out;
    }
}