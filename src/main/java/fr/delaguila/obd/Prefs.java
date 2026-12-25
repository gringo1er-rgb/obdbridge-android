package fr.delaguila.obd;

import android.content.SharedPreferences;

/**
 * Lecture centralisée des réglages d'envoi. Tout vient de l'interface :
 * aucune URL, aucun secret n'est compilé dans l'APK, ce qui rend l'app
 * utilisable avec n'importe quelle installation.
 */
public final class Prefs {

    public static final String K_URL = "url";
    public static final String K_AUTH = "auth";
    public static final String K_USER = "user";
    public static final String K_PASS = "pass";
    public static final String K_SECRET = "secret";
    public static final String K_TOKEN = "***";
    public static final String K_INTERVAL = "interval";
    public static final String K_UPLOAD = "upload";

    private Prefs() {}

    public static Collector.Target target(SharedPreferences p) {
        Collector.Target t = new Collector.Target();
        t.url = p.getString(K_URL, "");
        t.auth = p.getString(K_AUTH, Collector.AUTH_NONE);
        t.user = p.getString(K_USER, "");
        t.pass = p.getString(K_PASS, "");
        t.secret = p.getString(K_SECRET, "");
        t.token = p.getString(K_TOKEN, "");
        return t;
    }

    /** L'envoi n'a de sens qu'avec une URL renseignée. */
    public static boolean uploadEnabled(SharedPreferences p) {
        return p.getBoolean(K_UPLOAD, false) && target(p).usable();
    }

    public static int interval(SharedPreferences p) {
        return Math.max(2, p.getInt(K_INTERVAL, 10));
    }

    /** Description courte pour la ligne d'état de l'écran principal. */
    public static String describe(SharedPreferences p) {
        if (!p.getBoolean(K_UPLOAD, false)) return "désactivé";
        Collector.Target t = target(p);
        if (!t.usable()) return "activé mais SANS URL";
        String how;
        switch (t.auth) {
            case Collector.AUTH_BASIC: how = "basique · " + t.user; break;
            case Collector.AUTH_HMAC:  how = "signature HMAC"; break;
            case Collector.AUTH_TOKEN: how = "jeton"; break;
            default: how = "sans authentification";
        }
        return "activé toutes les " + interval(p) + " s · " + how;
    }
}
