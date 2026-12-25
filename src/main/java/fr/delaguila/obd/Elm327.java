package fr.delaguila.obd;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Couche transport + protocole ELM327.
 * Gère le Bluetooth classique (SPP/RFCOMM, les ELM327 « v1.5 ») et le BLE
 * (modules JDY08, HM-10, ELM327 « v2.1 ») derrière la même API send()/read().
 */
public class Elm327 {

    public static final UUID SPP_UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB");
    private static final UUID CCCD = UUID.fromString("00002902-0000-1000-8000-00805F9B34FB");

    public interface Log { void log(String line); }
    public interface StateListener { void onState(String state, String detail); }

    public enum Transport { CLASSIC, BLE }

    private final Context ctx;
    private final Log log;
    private StateListener stateListener;

    private volatile boolean closed;
    private Transport transport;

    // --- Bluetooth classique
    private BluetoothSocketHolder classic;

    // --- BLE
    private BluetoothGatt gatt;
    private BluetoothGattCharacteristic writeChar;
    private boolean writeNoResponse;
    private final Object bleConnected = new Object();
    private volatile boolean gattReady;

    // --- tampon de réception commun aux deux transports
    private final ByteArrayOutputStream rx = new ByteArrayOutputStream();
    private final Object rxLock = new Object();

    public Elm327(Context ctx, Log log) {
        this.ctx = ctx;
        this.log = log;
    }

    public void setStateListener(StateListener l) { this.stateListener = l; }

    private void state(String s, String d) {
        if (stateListener != null) stateListener.onState(s, d);
    }

    private void L(String s) { if (log != null) log.log(s); }

    // ======================================================================
    //  Connexion
    // ======================================================================

    /** Tente le Bluetooth classique, puis le BLE si la machine est connue en LE. */
    @SuppressLint("MissingPermission")
    public void connect(BluetoothDevice dev, Transport forced) throws Exception {
        closed = false;
        List<Transport> order = new ArrayList<>();
        if (forced != null) order.add(forced);
        else { order.add(Transport.CLASSIC); order.add(Transport.BLE); }

        Exception last = null;
        for (Transport t : order) {
            try {
                state("conn", t.name());
                if (t == Transport.CLASSIC) connectClassic(dev);
                else connectBle(dev);
                transport = t;
                L("Liaison établie (" + t + ")");
                init();
                return;
            } catch (Exception e) {
                last = e;
                L("Échec " + t + " : " + e.getClass().getSimpleName() + " — " + e.getMessage());
                closeQuietly();
            }
        }
        state("err", last == null ? "?" : last.getMessage());
        throw last != null ? last : new Exception("Connexion impossible");
    }

    @SuppressLint("MissingPermission")
    private void connectClassic(BluetoothDevice dev) throws Exception {
        BluetoothAdapter adapter = adapter();
        if (adapter == null) throw new Exception("Bluetooth indisponible");
        adapter.cancelDiscovery();

        Exception err;
        try {
            android.bluetooth.BluetoothSocket s =
                dev.createRfcommSocketToServiceRecord(SPP_UUID);
            s.connect();
            classic = new BluetoothSocketHolder(s);
        } catch (Exception e1) {
            err = e1;
            // Repli : socket RFCOMM non sécurisé (canal 1), fréquent sur les clones
            try {
                java.lang.reflect.Method m = dev.getClass()
                    .getMethod("createInsecureRfcommSocket", int.class);
                android.bluetooth.BluetoothSocket s =
                    (android.bluetooth.BluetoothSocket) m.invoke(dev, 1);
                s.connect();
                classic = new BluetoothSocketHolder(s);
                L("Repli RFCOMM canal 1 utilisé");
            } catch (Exception e2) {
                throw new Exception(e1.getMessage() != null ? e1.getMessage()
                        : e1.getClass().getSimpleName());
            }
        }
        in = classic.in; out = classic.out;
        startClassicReader();
    }

    /** Pousse les octets du socket RFCOMM dans le tampon commun. */
    private void startClassicReader() {
        Thread t = new Thread(() -> {
            byte[] buf = new byte[1024];
            try {
                while (!closed && in != null) {
                    int n = in.read(buf);
                    if (n < 0) break;
                    if (n > 0) {
                        byte[] slice = new byte[n];
                        System.arraycopy(buf, 0, slice, 0, n);
                        feed(slice);
                    }
                }
            } catch (Exception e) {
                if (!closed) L("Lecture RFCOMM interrompue : " + e.getMessage());
            }
        }, "elm-rfcomm-reader");
        t.setDaemon(true);
        t.start();
    }

    private OutputStream out;
    private InputStream in;

    private static final class BluetoothSocketHolder {
        final android.bluetooth.BluetoothSocket socket;
        final InputStream in; final OutputStream out;
        BluetoothSocketHolder(android.bluetooth.BluetoothSocket s) throws Exception {
            socket = s; in = s.getInputStream(); out = s.getOutputStream();
        }
        void close() { try { socket.close(); } catch (Exception ignored) {} }
    }

    @SuppressLint("MissingPermission")
    private void connectBle(BluetoothDevice dev) throws Exception {
        BluetoothManager mgr = (BluetoothManager) ctx.getSystemService(Context.BLUETOOTH_SERVICE);
        BluetoothAdapter adapter = mgr == null ? null : mgr.getAdapter();
        if (adapter == null) throw new Exception("BLE indisponible");
        adapter.cancelDiscovery();

        gattReady = false; writeChar = null;
        gatt = dev.connectGatt(ctx, false, bleCallback, BluetoothDevice.TRANSPORT_LE);
        if (gatt == null) throw new Exception("connectGatt a échoué");

        synchronized (bleConnected) {
            long end = System.currentTimeMillis() + 12000;
            while (!gattReady && System.currentTimeMillis() < end) {
                bleConnected.wait(end - System.currentTimeMillis());
            }
        }
        if (!gattReady) throw new Exception("Délai de connexion BLE dépassé");
        if (writeChar == null) throw new Exception("Pas de caractéristique d'écriture ELM trouvée");
    }

    private final BluetoothGattCallback bleCallback = new BluetoothGattCallback() {
        @SuppressLint("MissingPermission")
        @Override
        public void onConnectionStateChange(BluetoothGatt g, int status, int newState) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                try { g.requestMtu(185); } catch (Exception ignored) {}
                g.discoverServices();
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                synchronized (bleConnected) { gattReady = false; bleConnected.notifyAll(); }
                if (!closed) { state("lost", "BLE déconnecté"); L("BLE déconnecté (status " + status + ")"); }
            }
        }

        @Override
        public void onMtuChanged(BluetoothGatt g, int mtu, int status) {
            L("MTU BLE = " + mtu);
        }

        @SuppressLint("MissingPermission")
        @Override
        public void onServicesDiscovered(BluetoothGatt g, int status) {
            // On choisit n'importe quel service qui a une paire écriture + notification :
            // ça couvre FF00/FF01/FF02, FFE0/FFE1 (JDY08/HM-10) et le Nordic UART 6E40….
            for (BluetoothGattService svc : g.getServices()) {
                BluetoothGattCharacteristic w = null, n = null;
                for (BluetoothGattCharacteristic c : svc.getCharacteristics()) {
                    int p = c.getProperties();
                    if (w == null && (p & (BluetoothGattCharacteristic.PROPERTY_WRITE
                            | BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE)) != 0) w = c;
                    if (n == null && (p & (BluetoothGattCharacteristic.PROPERTY_NOTIFY
                            | BluetoothGattCharacteristic.PROPERTY_INDICATE)) != 0) n = c;
                }
                if (w != null && n != null) {
                    writeChar = w;
                    writeNoResponse = (w.getProperties()
                            & BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0;
                    g.setCharacteristicNotification(n, true);
                    BluetoothGattDescriptor d = n.getDescriptor(CCCD);
                    if (d != null) {
                        boolean ind = (n.getProperties()
                                & BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0;
                        d.setValue(ind ? BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
                                       : BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
                        g.writeDescriptor(d);
                    }
                    L("Service BLE retenu : " + svc.getUuid() + " (write " + w.getUuid() + ")");
                    break;
                }
            }
            synchronized (bleConnected) { gattReady = true; bleConnected.notifyAll(); }
        }

        @Override
        public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c) {
            feed(c.getValue());
        }

        @Override
        public void onCharacteristicWrite(BluetoothGatt g, BluetoothGattCharacteristic c, int status) {}
    };

    // ======================================================================
    //  ELM327
    // ======================================================================

    /** Séquence d'initialisation : reset, écho off, linefeed off, protocole auto. */
    public void init() throws Exception {
        state("init", "ELM327");
        String r = send("ATZ", 5000);
        L("ATZ → " + one(r));
        if (r == null || r.isEmpty()) throw new Exception("ELM327 muet (aucune réponse à ATZ)");
        r = send("ATE0", 2000); L("ATE0 → " + one(r));
        r = send("ATL0", 2000); L("ATL0 → " + one(r));
        r = send("ATSP0", 2000); L("ATSP0 → " + one(r));
        r = send("ATDP", 3000); L("Protocole : " + one(r));
        state("ready", "");
    }

    /** Envoie une commande AT et renvoie la réponse nettoyée. */
    public String send(String cmd, long timeoutMs) throws Exception {
        synchronized (rxLock) { rx.reset(); }
        byte[] payload = (cmd + "\r").getBytes(StandardCharsets.US_ASCII);
        write(payload);

        long deadline = System.currentTimeMillis() + timeoutMs;
        long lastByte = 0;
        StringBuilder sb = new StringBuilder();
        while (System.currentTimeMillis() < deadline && !closed) {
            byte[] chunk;
            synchronized (rxLock) {
                if (rx.size() == 0) {
                    try { rxLock.wait(60); } catch (InterruptedException ignored) {}
                }
                chunk = rx.toByteArray();
                if (chunk.length > 0) rx.reset();
            }
            if (chunk.length == 0) {
                // silence : on considère la réponse finie dès qu'on a déjà quelque chose
                if (sb.length() > 0 && System.currentTimeMillis() - lastByte > 220) break;
                continue;
            }
            sb.append(new String(chunk, StandardCharsets.ISO_8859_1));
            lastByte = System.currentTimeMillis();
            if (sb.indexOf(">") >= 0) break;
        }
        String r = clean(sb.toString());
        String stripped = stripEcho(cmd, r);
        if (!stripped.equals(r) && Elm327.echoLog)
            L("écho retiré sur « " + cmd + " » : [" + r + "] → [" + stripped + "]");
        return stripped;
    }

    public static boolean echoLog = true;

    /**
     * Certains clones ELM327 (V-LINK, certains « v2.1 ») ignorent ATE0 et
     * ré-émettent la commande devant la réponse. Sur « 03 » cela injecte 0x03
     * comme premier octet de données et décale toute la liste des défauts.
     * On ne retire l'écho que si la réponse commence réellement par la commande,
     * ce qui est sans effet quand l'écho est déjà désactivé.
     */
    public static String stripEcho(String cmd, String resp) {
        if (cmd == null || resp == null) return resp;
        String c = cmd.replace(" ", "").toUpperCase(Locale.US);
        String rs = resp.replace(" ", "").toUpperCase(Locale.US);
        if (c.isEmpty() || rs.length() <= c.length() || !rs.startsWith(c)) return resp;
        int consumed = 0, i = 0;
        while (i < resp.length() && consumed < c.length()) {
            if (resp.charAt(i) != ' ') consumed++;
            i++;
        }
        return resp.substring(i).trim();
    }

    public String send(String cmd) throws Exception { return send(cmd, 2500); }

    /** Envoie une commande OBD (mode+PID) et renvoie les octets utiles. */
    public int[] obd(String hexCmd, long timeoutMs) throws Exception {
        String r = send(hexCmd, timeoutMs);
        String up = r.toUpperCase(Locale.US);
        if (up.contains("NO DATA") || up.contains("UNABLE") || up.contains("BUSY")
                || up.contains("ERR") || up.contains("STOP")) return new int[0];
        List<Integer> vals = new ArrayList<>();
        for (String tok : up.split("\\s+")) {
            if (tok.length() != 2) continue;
            try { vals.add(Integer.parseInt(tok, 16)); } catch (NumberFormatException ignored) {}
        }
        int[] out = new int[vals.size()];
        for (int i = 0; i < out.length; i++) out[i] = vals.get(i);
        return out;
    }

    private void write(byte[] data) throws Exception {
        if (transport == Transport.BLE) {
            BluetoothGatt g = gatt;
            BluetoothGattCharacteristic c = writeChar;
            if (g == null || c == null) throw new Exception("BLE non prêt");
            c.setWriteType(writeNoResponse
                    ? BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                    : BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT);
            c.setValue(data);
            if (!g.writeCharacteristic(c)) throw new Exception("writeCharacteristic refusé");
        } else {
            if (out == null) throw new Exception("Socket fermé");
            out.write(data);
            out.flush();
        }
    }

    private void feed(byte[] b) {
        if (b == null) return;
        synchronized (rxLock) { rx.write(b, 0, b.length); rxLock.notifyAll(); }
    }

    /** Retire écho, prompts, blancs superflus. */
    private static String clean(String raw) {
        if (raw == null) return "";
        String s = raw.replace(">", " ").replace("\r", " ").replace("\n", " ");
        s = s.replaceAll("\\s+", " ").trim();
        // « OK » de fin de commande AT : O et K ne sont pas des chiffres hex, sans risque
        s = (" " + s + " ").replace(" OK ", " ");
        return s.trim();
    }

    private static String one(String s) {
        if (s == null) return "(vide)";
        s = s.replaceAll("\\s+", " ").trim();
        return s.isEmpty() ? "(vide)" : (s.length() > 90 ? s.substring(0, 90) + "…" : s);
    }

    // ======================================================================
    //  Divers
    // ======================================================================

    private BluetoothAdapter adapter() {
        BluetoothManager mgr = (BluetoothManager) ctx.getSystemService(Context.BLUETOOTH_SERVICE);
        return mgr == null ? null : mgr.getAdapter();
    }

    public Transport transport() { return transport; }
    public boolean isClosed() { return closed; }

    public void close() {
        closed = true;
        closeQuietly();
    }

    private void closeQuietly() {
        try { if (classic != null) { classic.close(); classic = null; } } catch (Exception ignored) {}
        try { if (gatt != null) { gatt.close(); gatt = null; } } catch (Exception ignored) {}
        in = null; out = null; writeChar = null; gattReady = false;
    }

    /** Liste des appareils déjà appairés (le plus simple pour un ELM327). */
    @SuppressLint("MissingPermission")
    public List<BluetoothDevice> bonded() {
        List<BluetoothDevice> l = new ArrayList<>();
        BluetoothAdapter a = adapter();
        if (a == null) return l;
        try { if (a.getBondedDevices() != null) l.addAll(a.getBondedDevices()); }
        catch (SecurityException ignored) {}
        return l;
    }

    @SuppressLint("MissingPermission")
    public BluetoothDevice remote(String mac) {
        BluetoothAdapter a = adapter();
        if (a == null) return null;
        try { return a.getRemoteDevice(mac); } catch (Exception e) { return null; }
    }

    public static boolean hasBluetooth(Context ctx) { return adapterOf(ctx) != null; }

    public static BluetoothAdapter adapterOf(Context ctx) {
        BluetoothManager mgr = (BluetoothManager) ctx.getSystemService(Context.BLUETOOTH_SERVICE);
        return mgr == null ? null : mgr.getAdapter();
    }
}