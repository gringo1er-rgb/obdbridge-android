package fr.delaguila.obd;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.IBinder;
import android.preference.PreferenceManager;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Service premier plan : garde la liaison ELM327, interroge les PID en boucle,
 * publie les valeurs sur le bus et les envoie au collecteur.
 */
public class ObdService extends Service {

    public static final String ACTION_CONNECT = "fr.delaguila.obd.CONNECT";
    public static final String ACTION_DISCONNECT = "fr.delaguila.obd.DISCONNECT";
    public static final String ACTION_STOP = "fr.delaguila.obd.STOP";
    public static final String ACTION_DTC = "fr.delaguila.obd.DTC";
    public static final String ACTION_CLEAR = "fr.delaguila.obd.CLEAR";
    public static final String ACTION_DIAG = "fr.delaguila.obd.DIAG";
    public static final String ACTION_DEMO = "fr.delaguila.obd.DEMO";
    public static final String EXTRA_MAC = "mac";
    public static final String EXTRA_TRANSPORT = "transport";

    private static final int NOTIF_ID = 4201;
    private static final String CH_ID = "obd_live";

    private Elm327 elm;
    private Thread pollThread, uploadThread;
    private volatile boolean alive;
    private volatile boolean wantDtc, wantClear, wantDiag, wantFlush;
    private final Map<String, Double> snapshot = new ConcurrentHashMap<>();
    private SharedPreferences prefs;

    @Override
    public void onCreate() {
        super.onCreate();
        prefs = PreferenceManager.getDefaultSharedPreferences(this);
        createChannel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? "" : intent.getAction();
        if (action == null) action = "";

        if (ACTION_STOP.equals(action)) { shutdown(); stopSelf(); return START_NOT_STICKY; }

        startForegroundCompat();
        Bus.running = true;

        if (ACTION_DTC.equals(action)) { wantDtc = true; ensurePolling(); return START_STICKY; }
        if (ACTION_CLEAR.equals(action)) { wantClear = true; ensurePolling(); return START_STICKY; }
        if (ACTION_DIAG.equals(action)) { wantDiag = true; ensurePolling(); return START_STICKY; }
        if (ACTION_DEMO.equals(action)) { stopPolling(); startForegroundCompat(); demo(); return START_STICKY; }
        if (ACTION_DISCONNECT.equals(action)) { stopPolling(); Bus.state = "idle"; Bus.fire(); return START_STICKY; }

        if (ACTION_CONNECT.equals(action)) {
            String mac = intent.getStringExtra(EXTRA_MAC);
            String tr = intent.getStringExtra(EXTRA_TRANSPORT);
            if (mac == null || mac.isEmpty()) { Bus.state = "err"; Bus.detail = "Aucun appareil choisi"; Bus.fire(); return START_STICKY; }
            stopPolling();
            startPolling(mac, tr);
        } else if (!Bus.values.isEmpty() && pollThread == null) {
            String mac = prefs.getString("mac", "");
            if (!mac.isEmpty()) startPolling(mac, prefs.getString("transport", ""));
        }
        return START_STICKY;
    }

    private void startPolling(String mac, String tr) {
        alive = true;
        Bus.state = "conn"; Bus.detail = mac; Bus.fire();
        pollThread = new Thread(() -> run(mac, tr), "obd-poll");
        pollThread.setDaemon(true);
        pollThread.start();

        uploadThread = new Thread(this::runUpload, "obd-upload");
        uploadThread.setDaemon(true);
        uploadThread.start();
    }

    private void ensurePolling() { Bus.fire(); }

    private void stopPolling() {
        alive = false;
        if (pollThread != null) { pollThread.interrupt(); pollThread = null; }
        if (uploadThread != null) { uploadThread.interrupt(); uploadThread = null; }
        if (elm != null) { elm.close(); elm = null; }
        Bus.state = "idle"; Bus.detail = ""; Bus.fire();
    }

    private void shutdown() {
        stopPolling();
        Bus.clearData();
        Bus.running = false;
    }

    // ======================================================================
    //  Boucle de lecture
    // ======================================================================

    private void run(String mac, String tr) {
        try {
            elm = new Elm327(this, Bus::logLine);
            elm.setStateListener((s, d) -> { Bus.state = s; Bus.detail = d; Bus.fire(); });

            Elm327.Transport forced = null;
            if ("CLASSIC".equals(tr)) forced = Elm327.Transport.CLASSIC;
            if ("BLE".equals(tr)) forced = Elm327.Transport.BLE;

            android.bluetooth.BluetoothDevice dev = elm.remote(mac);
            if (dev == null) throw new Exception("Adresse Bluetooth invalide : " + mac);
            elm.connect(dev, forced);

            Bus.transport = elm.transport().name();
            Bus.deviceName = safeName(dev);

            // 1) quels PID sont réellement supportés
            List<Pid.Def> defs = new ArrayList<>();
            int[] sup = elm.obd("0100", 3000);
            // Réponse mode 01 PID 00 : 0x40 0x00 puis les octets du masque
            // (0x41 n'apparaît que pour les PID >= 1 : ne surtout pas le supposer ici).
            if (sup.length >= 3 && (sup[0] == 0x40 || sup[0] == 0x41) && sup[1] == 0x00) {
                int[] mask = new int[sup.length - 2];
                System.arraycopy(sup, 2, mask, 0, mask.length);
                defs = Pid.supported(mask);
                Bus.logLine("Masque 0100 : " + hex(sup) + " → " + mask.length
                        + " octets → " + defs.size() + " PID");
            } else {
                Bus.logLine("0100 inexploitable (" + hex(sup) + "), liste par défaut utilisée");
                defs = new ArrayList<>();
                for (Pid.Def d : Pid.ALL) defs.add(d);
                defs.add(Pid.VOLTS);
            }

            Bus.state = "ready"; Bus.fire();

            // 2) boucle de interrogation
            while (alive) {
                long t0 = System.currentTimeMillis();

                for (Pid.Def d : defs) {
                    if (!alive) return;
                    if (d.pid == 0x01) continue;   // traité à part
                    try {
                        int[] r = elm.obd(d.hex(), 1800);
                        if (r.length >= 3 && r[0] == 0x41 && r[1] == d.pid) {
                            int[] body = new int[r.length - 2];
                            System.arraycopy(r, 2, body, 0, body.length);
                            Double v = Pid.decode(d.pid, body);
                            if (v != null) {
                                snapshot.put(d.key, v);
                                Bus.values.put(d.key, v);
                                Bus.units.put(d.key, d.unit);
                                Bus.stamps.put(d.key, System.currentTimeMillis());
                            }
                        }
                    } catch (Exception e) {
                        if (!alive) return;
                    }
                    Bus.fire();
                }

                // MIL et nombre de défauts confirmés : le seul indicateur fiable
                // quand le dongle ne sait pas faire les modes 07 et 0A.
                try {
                    int[] r = elm.obd("0101", 1500);
                    if (r.length >= 3 && r[0] == 0x41 && r[1] == 0x01) {
                        int a = r[2] & 0xFF;
                        Bus.milOn = (a & 0x80) != 0;
                        Bus.milCount = a & 0x7F;
                    }
                } catch (Exception ignored) {}
                try {
                    int[] r = elm.obd("0102", 1500);
                    if (r.length >= 4 && r[0] == 0x41 && r[1] == 0x02)
                        Bus.freezeDtc = Dtc.fromBytes(r[2] & 0xFF, r[3] & 0xFF);
                } catch (Exception ignored) {}

                // tension batterie via la commande native de l'ELM327
                try {
                    String v = elm.send("ATRV", 1500);
                    String digits = v.replaceAll("[^0-9.]", "");
                    if (!digits.isEmpty()) {
                        double volts = Double.parseDouble(digits);
                        snapshot.put("voltage", volts);
                        Bus.values.put("voltage", volts);
                        Bus.units.put("voltage", "V");
                        Bus.stamps.put("voltage", System.currentTimeMillis());
                    }
                } catch (Exception ignored) {}

                if (wantDiag) { wantDiag = false; doFullDiag(); wantFlush = true; }
                if (wantDtc || wantClear) {
                    if (wantClear) { doClear(); wantClear = false; }
                    if (wantDtc) { doDtc(); wantDtc = false; wantFlush = true; }
                }

                long elapsed = System.currentTimeMillis() - t0;
                sleep(Math.max(250, 1000 - elapsed));
            }
        } catch (Exception e) {
            if (alive) {
                Bus.state = "err";
                Bus.detail = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                Bus.logLine("ERREUR : " + Bus.detail);
                Bus.fire();
            }
        } finally {
            alive = false;
            if (elm != null) { elm.close(); elm = null; }
        }
    }

    /**
     * Diagnostic complet : mémorisés (03), en attente (07), permanents (0A) et
     * rapports de test bruts (06). Les permanents survivent à une coupure de
     * batterie : ce sont eux qui disent si le défaut est réellement là maintenant.
     */
    /**
     * Diagnostic complet. Sur ce dongle les modes 07 et 0A ne renvoient rien de
     * fiable (voir Dtc), donc l'autorité « le défaut est-il actif » vient du PID
     * 0101 : bit 7 = MIL commandé, bits 0-6 = nombre de défauts confirmés.
     * Le mode 06 est stocké brut, son format dépend entièrement du clone.
     */
    /**
     * Jeu de valeurs realistes sans vehicule : sert verifier l'affichage, le
     * widget et le trajet d'envoi quand aucune voiture n'est branchee.
     * Valeurs de croisiere plausibles pour un 1.4 Turbo essence.
     */
    private void demo() {
        Bus.transport = "DEMO";
        Bus.deviceName = "Simulateur";
        Bus.state = "ready";
        Bus.milOn = false;
        Bus.milCount = 0;
        Bus.freezeDtc = "";
        Bus.dtcs.clear(); Bus.dtcs.add("P0043");
        Bus.pending.clear(); Bus.permanent.clear();
        Bus.rawDiag = "03: 43 00 43\n0101: 41 01 00 07";
        Bus.diagStamp = Collector.describe(System.currentTimeMillis());
        snapshot.clear(); Bus.clearData();
        double[][] v = {
            {0x0D, 78}, {0x0C, 2145}, {0x05, 92}, {0x0F, 26}, {0x11, 34},
            {0x04, 46.3}, {0x10, 4.82}, {0x0B, 78}, {0x0E, 24.5}, {0x2F, 62},
            {0x66, 94}, {0x51, 6.35}, {0x06, 1.6}, {0x07, -2.3}, {0x42, 13.9},
        };
        long now = System.currentTimeMillis();
        for (double[] pair : v) {
            Pid.Def d = Pid.byPid((int) pair[0]);
            if (d == null) continue;
            Bus.values.put(d.key, pair[1]);
            Bus.units.put(d.key, d.unit);
            Bus.stamps.put(d.key, now);
            snapshot.put(d.key, pair[1]);
        }
        Bus.values.put("voltage", 13.9); Bus.units.put("voltage", "V"); Bus.stamps.put("voltage", now);
        snapshot.put("voltage", 13.9);
        Bus.lastPost = "mode démo";
        Bus.logLine("Mode démo : valeurs simulées, aucun dongle requis");
        Bus.fire();
    }

    private void doFullDiag() {
        Bus.logLine("===== DIAGNOSTIC COMPLET =====");
        StringBuilder raw = new StringBuilder();
        try {
            String r3 = elm.send("03", 5000);
            Bus.dtcs.clear(); Bus.dtcs.addAll(Dtc.decode(r3, 0x43));
            raw.append("03: ").append(r3).append('\n');
            Bus.logLine("03 mémorisés  → " + r3 + "   ⇒ " + Bus.dtcs);
        } catch (Exception e) { Bus.logLine("mode 03 : " + e.getMessage()); }

        try {
            int[] r = elm.obd("0101", 2000);
            if (r.length >= 3 && r[0] == 0x41 && r[1] == 0x01) {
                int a = r[2] & 0xFF;
                Bus.milOn = (a & 0x80) != 0;
                Bus.milCount = a & 0x7F;
                raw.append("0101: ").append(hex(r)).append('\n');
                Bus.logLine("0101 → " + hex(r) + "   ⇒ voyant "
                        + (Bus.milOn ? "ALLUMÉ" : "éteint") + ", " + Bus.milCount + " confirmé(s)");
            } else {
                Bus.logLine("0101 → réponse inexploitable : " + hex(r));
                raw.append("0101: ").append(hex(r)).append('\n');
            }
        } catch (Exception e) { Bus.logLine("PID 0101 : " + e.getMessage()); }

        try {
            int[] r = elm.obd("0102", 2000);
            if (r.length >= 4 && r[0] == 0x41 && r[1] == 0x02) {
                Bus.freezeDtc = Dtc.fromBytes(r[2] & 0xFF, r[3] & 0xFF);
                raw.append("0102: ").append(hex(r)).append('\n');
                Bus.logLine("0102 → " + hex(r) + "   ⇒ freeze frame " + Bus.freezeDtc);
            }
        } catch (Exception e) { Bus.logLine("PID 0102 : " + e.getMessage()); }

        // 07 et 0A : capturés pour le diagnostic, jamais publiés comme des défauts
        try {
            String r7 = elm.send("07", 5000);
            String rA = elm.send("0A", 5000);
            raw.append("07: ").append(r7).append('\n').append("0A: ").append(rA);
            Bus.logLine("07 brut → " + r7 + " | 0A brut → " + rA + "   (non interprétés)");
        } catch (Exception e) { Bus.logLine("modes 07/0A : " + e.getMessage()); }

        try {
            StringBuilder sb = new StringBuilder();
            sb.append("06 → ").append(elm.send("06", 6000)).append('\n');
            for (String mid : new String[]{"01", "02", "03", "04", "05", "06"}) {
                String t = elm.send("06 " + mid, 4000);
                if (t != null && !t.isEmpty() && !t.toUpperCase(Locale.US).contains("NO DATA"))
                    sb.append("06 ").append(mid).append(" → ").append(t).append('\n');
            }
            Bus.rawTests = sb.toString().trim();
        } catch (Exception e) { Bus.logLine("mode 06 : " + e.getMessage()); }

        Bus.rawDiag = raw.toString().trim();
        Bus.diagStamp = Collector.describe(System.currentTimeMillis());
        Bus.fire();
    }

    private void doDtc() {
        try {
            Bus.logLine("Mode 03 — lecture des défauts…");
            String r = elm.send("03", 4000);
            Bus.logLine("03 → " + r);
            List<String> codes = Dtc.decode(r);
            Bus.dtcs.clear();
            Bus.dtcs.addAll(codes);
            Bus.logLine(codes.isEmpty() ? "Aucun code défaut mémorisé" : codes.size() + " code(s) : " + codes);
            Bus.fire();
        } catch (Exception e) { Bus.logLine("Lecture défauts échouée : " + e.getMessage()); }
    }

    private void doClear() {
        try {
            Bus.logLine("Mode 04 — effacement des défauts…");
            Bus.logLine("04 → " + elm.send("04", 6000));
            Bus.dtcs.clear();
        } catch (Exception e) { Bus.logLine("Effacement échoué : " + e.getMessage()); }
    }

    // ======================================================================
    //  Boucle d'envoi
    // ======================================================================

    private void runUpload() {
        while (alive) {
            try {
                int interval = prefs.getInt("interval", 10);
                if (wantFlush) wantFlush = false; else sleep(interval * 1000L);
                if (!alive) return;
                if (!prefs.getBoolean("upload", true)) continue;
                String url = prefs.getString("url", BuildConfig.COLLECTOR_URL);
                if (url.isEmpty() || snapshot.isEmpty()) continue;

                JSONObject body = new JSONObject();
                body.put("device", android.os.Build.MODEL);
                body.put("app", "OBD-Bridge");
                body.put("ts", System.currentTimeMillis() / 1000L);
                body.put("transport", Bus.transport);
                body.put("obd", Bus.deviceName);
                body.put("state", Bus.state);
                body.put("items", new JSONObject(new HashMap<>(snapshot)));
                JSONObject u = new JSONObject();
                u.put("speed", "km/h"); u.put("rpm", "tr/min"); u.put("coolant", "°C");
                u.put("voltage", "V"); u.put("fuel_level", "%"); u.put("intake_temp", "°C");
                body.put("units", u);
                org.json.JSONArray ja = new org.json.JSONArray();
                for (String c : Bus.dtcs) ja.put(c);
                body.put("dtcs", ja);
                if (!Bus.rawTests.isEmpty()) body.put("tests", Bus.rawTests);
                if (!Bus.diagStamp.isEmpty()) body.put("diag", Bus.diagStamp);
                if (!Bus.rawDiag.isEmpty()) body.put("diag_raw", Bus.rawDiag);
                body.put("version", BuildConfig.VERSION_NAME);
                body.put("mil_on", Bus.milOn);
                body.put("mil_count", Bus.milCount);
                if (!Bus.freezeDtc.isEmpty()) body.put("freeze_dtc", Bus.freezeDtc);
                if (!Bus.unsupportedModes.isEmpty()) body.put("modes_absents", Bus.unsupportedModes);

                Collector.Result res = Collector.post(url, prefs.getString("token", BuildConfig.COLLECTOR_TOKEN), body);
                Bus.lastPost = (res.ok ? "OK " : "HTTP ") + res.code + " · " + res.detail;
                Bus.logLine("Envoi " + (res.ok ? "accepté" : "REFUSÉ") + " → " + Bus.lastPost);
                Bus.fire();
                if (Thread.currentThread().isInterrupted()) return;
            } catch (Exception e) {
                if (Thread.currentThread().isInterrupted()) return;
                Bus.logLine("Envoi impossible : " + e.getMessage());
            }
        }
    }

    // ======================================================================
    //  Notification
    // ======================================================================

    private void startForegroundCompat() {
        Intent i = new Intent(this, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(this, 0, i,
                Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
        Double sp = Bus.values.get("speed");
        Double rpm = Bus.values.get("rpm");
        String text = Bus.state.equals("ready")
                ? String.format(Locale.FRANCE, "%s · %.0f km/h · %.0f tr/min",
                        Bus.transport, sp == null ? 0 : sp, rpm == null ? 0 : rpm)
                : Bus.state + (Bus.detail.isEmpty() ? "" : " · " + Bus.detail);

        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CH_ID) : new Notification.Builder(this);
        Notification n = b.setContentTitle(getString(R.string.app_name))
                .setContentText(text)
                .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
                .setContentIntent(pi).setOngoing(true).build();

        if (Build.VERSION.SDK_INT >= 34)
            startForeground(NOTIF_ID, n, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
        else startForeground(NOTIF_ID, n);
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm.getNotificationChannel(CH_ID) == null) {
            nm.createNotificationChannel(new NotificationChannel(CH_ID,
                    getString(R.string.notif_ch_name), NotificationManager.IMPORTANCE_LOW));
        }
    }

    // ======================================================================

    private static String safeName(android.bluetooth.BluetoothDevice d) {
        try { String n = d.getName(); return n == null || n.isEmpty() ? d.getAddress() : n; }
        catch (SecurityException e) { return d.getAddress(); }
    }

    private static String hex(int[] a) {
        StringBuilder sb = new StringBuilder();
        for (int v : a) sb.append(String.format("%02X ", v));
        return sb.toString().trim();
    }

    private static void sleep(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override public void onDestroy() { shutdown(); super.onDestroy(); }
    @Override public IBinder onBind(Intent i) { return null; }
}