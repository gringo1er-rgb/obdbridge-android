package fr.delaguila.obd;

import android.os.Handler;
import android.os.Looper;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/** Petit bus de communication statique entre le service et l'interface. */
public final class Bus {

    public interface Listener { void onUpdate(); }

    public static final Map<String, Double> values = new ConcurrentHashMap<>();
    public static final Map<String, String> units = new ConcurrentHashMap<>();
    public static final Map<String, Long> stamps = new ConcurrentHashMap<>();
    public static final List<String> dtcs = new CopyOnWriteArrayList<>();
    public static final List<String> pending = new CopyOnWriteArrayList<>();
    public static final List<String> permanent = new CopyOnWriteArrayList<>();
    public static volatile String rawTests = "";
    public static volatile String diagStamp = "";
    public static volatile String rawDiag = "";
    public static volatile int milCount = -1;
    public static volatile boolean milOn;
    public static volatile String freezeDtc = "";
    public static volatile String unsupportedModes = "";
    public static final List<String> log = new CopyOnWriteArrayList<>();

    public static volatile String state = "idle";
    public static volatile String detail = "";
    public static volatile String transport = "";
    public static volatile String deviceName = "";
    public static volatile String lastPost = "jamais";
    public static volatile boolean running;

    private static final List<WeakReference<Listener>> listeners = new ArrayList<>();
    private static final Handler main = new Handler(Looper.getMainLooper());

    private Bus() {}

    public static void add(Listener l) {
        for (WeakReference<Listener> r : listeners) if (r.get() == l) return;
        listeners.add(new WeakReference<>(l));
    }

    public static void remove(Listener l) {
        for (int i = listeners.size() - 1; i >= 0; i--) {
            Listener l2 = listeners.get(i).get();
            if (l2 == null || l2 == l) listeners.remove(i);
        }
    }

    public static void fire() {
        main.post(() -> {
            for (WeakReference<Listener> r : new ArrayList<>(listeners)) {
                Listener l = r.get();
                if (l != null) l.onUpdate();
            }
        });
    }

    public static void logLine(String s) {
        log.add(s);
        while (log.size() > 400) log.remove(0);
        fire();
    }

    public static void clearData() {
        values.clear(); units.clear(); stamps.clear();
    }
}