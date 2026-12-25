package fr.delaguila.obd;

import android.Manifest;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.preference.PreferenceManager;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.GridLayout;
import android.widget.SeekBar;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.json.JSONArray;
import org.json.JSONObject;

public class MainActivity extends AppCompatActivity implements Bus.Listener {

    private static final int REQ_PERMS = 10;

    private Spinner spinner;
    private EditText macManual;
    private TextView status, dtcList, uploadState, logView, bigValue, bigLabel, secValue, secLabel, thdValue, thdLabel;
    private GridLayout grid;
    private SharedPreferences prefs;
    private final List<BluetoothDevice> devices = new ArrayList<>();
    private final java.util.Map<String, TextView> gridValue = new java.util.HashMap<>();

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        setContentView(R.layout.activity_main);
        setSupportActionBar(findViewById(R.id.toolbar));
        prefs = PreferenceManager.getDefaultSharedPreferences(this);

        spinner = findViewById(R.id.devices);
        macManual = findViewById(R.id.mac_manual);
        status = findViewById(R.id.status);
        dtcList = findViewById(R.id.dtc_list);
        uploadState = findViewById(R.id.upload_state);
        logView = findViewById(R.id.log);
        bigValue = findViewById(R.id.big_value);
        bigLabel = findViewById(R.id.big_label);
        secValue = findViewById(R.id.sec_value);
        secLabel = findViewById(R.id.sec_label);
        thdValue = findViewById(R.id.thd_value);
        thdLabel = findViewById(R.id.thd_label);
        grid = findViewById(R.id.grid);

        findViewById(R.id.btn_scan).setOnClickListener(v -> { refreshDevices(); });
        findViewById(R.id.btn_connect).setOnClickListener(v -> connect());
        findViewById(R.id.btn_disconnect).setOnClickListener(v ->
                send(new Intent(ObdService.ACTION_DISCONNECT)));
        findViewById(R.id.btn_dtc).setOnClickListener(v -> send(new Intent(ObdService.ACTION_DTC)));
        findViewById(R.id.btn_diag).setOnClickListener(v -> send(new Intent(ObdService.ACTION_DIAG)));
        findViewById(R.id.btn_settings).setOnClickListener(v -> showSettings());
        findViewById(R.id.btn_clear).setOnClickListener(v -> confirmClear());

        // une valeur périmée ou -1 (aucune sélection au moment de l'enregistrement)
        // laissait les trois cases vides : on retombe toujours sur « Auto »
        int tr = prefs.getInt("transport_choice", R.id.tr_auto);
        if (tr != R.id.tr_classic && tr != R.id.tr_ble) tr = R.id.tr_auto;
        ((android.widget.RadioGroup) findViewById(R.id.transports)).check(tr);

        refreshDevices();
        askPerms();
        if (getIntent() != null && getIntent().getBooleanExtra("demo", false)) demo();
        Bus.add(this);
        onUpdate();
    }

    @Override protected void onResume() { super.onResume(); Bus.add(this); onUpdate(); }
    @Override protected void onPause() { super.onPause(); Bus.remove(this); }
    @Override protected void onDestroy() { super.onDestroy(); Bus.remove(this); }

    // ── permissions ────────────────────────────────────────────────────────
    private void askPerms() {
        List<String> need = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 31) {
            for (String p : new String[]{Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN})
                if (ContextCompat.checkSelfPermission(this, p) != PackageManager.PERMISSION_GRANTED) need.add(p);
        }
        if (Build.VERSION.SDK_INT >= 33
                && ContextCompat.checkSelfPermission(this, "android.permission.POST_NOTIFICATIONS")
                    != PackageManager.PERMISSION_GRANTED) need.add("android.permission.POST_NOTIFICATIONS");
        if (!need.isEmpty())
            ActivityCompat.requestPermissions(this, need.toArray(new String[0]), REQ_PERMS);
    }

    // ── appareils ──────────────────────────────────────────────────────────
    @SuppressWarnings("MissingPermission")
    private void refreshDevices() {
        devices.clear();
        BluetoothAdapter a = Elm327.adapterOf(this);
        if (a == null) {
            toast("Cet appareil n'a pas de Bluetooth");
            return;
        }
        if (!a.isEnabled()) {
            status.setText("Bluetooth éteint — active-le dans les Réglages");
            status.setTextColor(ContextCompat.getColor(this, R.color.err));
        }
        try {
            if (a.getBondedDevices() != null) {
                List<BluetoothDevice> l = new ArrayList<>(a.getBondedDevices());
                for (BluetoothDevice d : l) devices.add(d);
            }
        } catch (SecurityException ignored) {}

        List<String> names = new ArrayList<>();
        for (BluetoothDevice d : devices) {
            String n = safeName(d);
            names.add(n + "  ·  " + d.getAddress());
        }
        if (names.isEmpty()) names.add("Aucun appareil appairé");
        ArrayAdapter<String> ad = new ArrayAdapter<>(this,
                android.R.layout.simple_spinner_dropdown_item, names);
        spinner.setAdapter(ad);
        Bus.logLine("Appairés : " + (devices.size()));
    }

    @SuppressWarnings("MissingPermission")
    private String safeName(BluetoothDevice d) {
        try { String n = d.getName(); return TextUtils.isEmpty(n) ? d.getAddress() : n; }
        catch (SecurityException e) { return d.getAddress(); }
    }

    // ── connexion ──────────────────────────────────────────────────────────
    private void connect() {
        String mac = macManual.getText().toString().trim().toUpperCase(Locale.US);
        String transport = "";
        int checked = ((android.widget.RadioGroup) findViewById(R.id.transports)).getCheckedRadioButtonId();
        if (checked == R.id.tr_classic) transport = "CLASSIC";
        if (checked == R.id.tr_ble) transport = "BLE";

        if (mac.length() < 17) {
            int pos = spinner.getSelectedItemPosition();
            if (pos >= 0 && pos < devices.size()) {
                mac = devices.get(pos).getAddress();
            } else {
                status.setText("Choisis un dongle appairé ou saisis son adresse MAC");
                status.setTextColor(ContextCompat.getColor(this, R.color.err));
                return;
            }
        }
        prefs.edit().putString("mac", mac).putString("transport", transport)
                .putInt("transport_choice", checked).apply();

        Intent i = new Intent(ObdService.ACTION_CONNECT, null, this, ObdService.class);
        i.putExtra(ObdService.EXTRA_MAC, mac);
        i.putExtra(ObdService.EXTRA_TRANSPORT, transport);
        send(i);
    }

    private void send(Intent i) {
        i.setClass(this, ObdService.class);
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(i); else startService(i);
    }

    private void confirmClear() {
        new AlertDialog.Builder(this)
                .setTitle("Effacer les codes défaut ?")
                .setMessage("Le voyant moteur s'éteindra et l'historique des pannes du calculateur sera perdu. À ne faire qu'après réparation.")
                .setNegativeButton("Annuler", null)
                .setPositiveButton("Effacer", (d, w) -> send(new Intent(ObdService.ACTION_CLEAR)))
                .show();
    }

    // ── menu ───────────────────────────────────────────────────────────────
    @Override public boolean onCreateOptionsMenu(Menu m) { getMenuInflater().inflate(R.menu.main_menu, m); return true; }

    @Override public boolean onOptionsItemSelected(MenuItem item) {
        if (item.getItemId() == R.id.menu_settings) { showSettings(); return true; }
        if (item.getItemId() == R.id.menu_clearlog) { Bus.log.clear(); onUpdate(); return true; }
        return super.onOptionsItemSelected(item);
    }

    private static final String[] AUTH_LABELS = {
            "Aucune", "Basique (identifiant + mot de passe)",
            "Signature Hermes (HMAC)", "Jeton X-OBD-Token" };
    private static final String[] AUTH_VALUES = {
            Collector.AUTH_NONE, Collector.AUTH_BASIC, Collector.AUTH_HMAC, Collector.AUTH_TOKEN };

    private void showSettings() {
        View v = getLayoutInflater().inflate(R.layout.dialog_settings, null);
        CheckBox cb = v.findViewById(R.id.cb_upload);
        EditText url = v.findViewById(R.id.in_url);
        EditText user = v.findViewById(R.id.in_user);
        EditText pass = v.findViewById(R.id.in_pass);
        EditText secret = v.findViewById(R.id.in_secret);
        EditText token = v.findViewById(R.id.in_token);
        EditText tok = token;
        SeekBar sb = v.findViewById(R.id.sb_interval);
        TextView lbl = v.findViewById(R.id.lbl_interval);
        android.widget.Spinner spAuth = v.findViewById(R.id.sp_auth);
        android.widget.LinearLayout boxBasic = v.findViewById(R.id.box_basic);

        url.setText(prefs.getString(Prefs.K_URL, ""));
        user.setText(prefs.getString(Prefs.K_USER, ""));
        pass.setText(prefs.getString(Prefs.K_PASS, ""));
        secret.setText(prefs.getString(Prefs.K_SECRET, ""));
        tok.setText(prefs.getString(Prefs.K_TOKEN, ""));
        String auth = prefs.getString(Prefs.K_AUTH, Collector.AUTH_NONE);
        int idx = 0;
        for (int k = 0; k < AUTH_VALUES.length; k++) if (AUTH_VALUES[k].equals(auth)) idx = k;
        spAuth.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item,
                AUTH_LABELS));
        spAuth.setSelection(idx);
        boxBasic.setVisibility(idx == 1 ? View.VISIBLE : View.GONE);
        secret.setVisibility(idx == 2 ? View.VISIBLE : View.GONE);
        tok.setVisibility(idx == 3 ? View.VISIBLE : View.GONE);
        spAuth.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(android.widget.AdapterView<?> a, View view,
                                                 int position, long id) {
                boxBasic.setVisibility(position == 1 ? View.VISIBLE : View.GONE);
                secret.setVisibility(position == 2 ? View.VISIBLE : View.GONE);
                tok.setVisibility(position == 3 ? View.VISIBLE : View.GONE);
            }
            @Override public void onNothingSelected(android.widget.AdapterView<?> a) {}
        });

        cb.setChecked(prefs.getBoolean(Prefs.K_UPLOAD, false));
        int iv = Prefs.interval(prefs);
        sb.setProgress(Math.max(2, Math.min(120, iv)));
        lbl.setText(iv + " s");
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean u) { lbl.setText(Math.max(2, p) + " s"); }
            @Override public void onStartTrackingTouch(SeekBar s) {}
            @Override public void onStopTrackingTouch(SeekBar s) {}
        });

        android.widget.Button testBtn = v.findViewById(R.id.btn_test);
        TextView testRes = v.findViewById(R.id.test_result);
        testBtn.setOnClickListener(bv -> {
            Collector.Target t = new Collector.Target();
            t.url = url.getText().toString().trim();
            t.auth = AUTH_VALUES[Math.max(0, Math.min(AUTH_VALUES.length - 1, spAuth.getSelectedItemPosition()))];
            t.user = user.getText().toString().trim();
            t.pass = pass.getText().toString();
            t.secret = secret.getText().toString().trim();
            t.token = tok.getText().toString().trim();
            if (!t.usable()) { testRes.setText("Renseigne d'abord l'URL du collecteur."); return; }
            testRes.setText("Envoi en cours…");
            new Thread(() -> {
                String msg;
                try {
                    JSONObject o = new JSONObject();
                    o.put("device", Build.MODEL + " (test)");
                    o.put("app", "OBD-Bridge");
                    o.put("version", BuildConfig.VERSION_NAME);
                    o.put("ts", System.currentTimeMillis() / 1000L);
                    o.put("state", "test");
                    o.put("transport", "TEST");
                    JSONObject items = new JSONObject();
                    items.put("speed", 50); items.put("rpm", 2000);
                    items.put("coolant", 85); items.put("voltage", 12.6);
                    o.put("items", items);
                    o.put("dtcs", new JSONArray());
                    Collector.Result r = Collector.post(t, o);
                    msg = (r.ok ? "✓ Accepté — HTTP " : "✗ Refusé — HTTP ") + r.code + " · " + r.detail;
                } catch (Exception e) {
                    msg = "✗ " + e.getClass().getSimpleName() + " · " + e.getMessage();
                }
                final String out = msg;
                runOnUiThread(() -> testRes.setText(out));
            }).start();
        });

        new AlertDialog.Builder(this).setView(v)
                .setPositiveButton("Enregistrer", (d, w) -> {
                    prefs.edit()
                            .putBoolean(Prefs.K_UPLOAD, cb.isChecked())
                            .putString(Prefs.K_URL, url.getText().toString().trim())
                            .putString(Prefs.K_AUTH,
                                    AUTH_VALUES[Math.max(0, Math.min(AUTH_VALUES.length - 1,
                                            spAuth.getSelectedItemPosition()))])
                            .putString(Prefs.K_USER, user.getText().toString().trim())
                            .putString(Prefs.K_PASS, pass.getText().toString())
                            .putString(Prefs.K_SECRET, secret.getText().toString().trim())
                            .putString(Prefs.K_TOKEN, tok.getText().toString().trim())
                            .putInt(Prefs.K_INTERVAL, Math.max(2, sb.getProgress()))
                            .apply();
                    Bus.logLine("Réglages enregistrés — " + Prefs.describe(prefs));
                    onUpdate();
                })
                .setNegativeButton("Fermer", null)
                .show();
    }

    // ── rafraîchissement ───────────────────────────────────────────────────
    @Override public void onUpdate() {
        if (isFinishing()) return;
        String s = Bus.state;
        boolean ready = "ready".equals(s);
        status.setText(label(s) + (Bus.detail.isEmpty() || ready ? "" : " — " + Bus.detail));
        status.setTextColor(ContextCompat.getColor(this,
                ready ? R.color.accent : "err".equals(s) ? R.color.err : R.color.warn));

        show(bigValue, bigLabel, "speed", "Vitesse", "km/h");
        show(secValue, secLabel, "rpm", "Régime", "tr/min");
        show(thdValue, thdLabel, "voltage", "Tension", "V");

        buildGrid();
        refreshGrid();

        StringBuilder dl = new StringBuilder();
        if (Bus.milCount >= 0) {
            dl.append(Bus.milOn ? "Voyant moteur ALLUMÉ" : "Voyant moteur éteint")
              .append(" · ").append(Bus.milCount).append(" défaut(s) confirmé(s)");
            if (!Bus.freezeDtc.isEmpty()) dl.append(" · freeze ").append(Bus.freezeDtc);
        } else if (!Bus.dtcs.isEmpty()) {
            dl.append("mémorisés ").append(Bus.dtcs);
        } else {
            dl.append(Bus.diagStamp.isEmpty() ? "aucun défaut relevé"
                    : "aucun défaut — diag " + Bus.diagStamp);
        }
        if (!Bus.dtcs.isEmpty() && Bus.milCount >= 0 && !Bus.milOn)
            dl.append("\nmémorisés ").append(Bus.dtcs).append(" (code ancien, MIL non commandé)");
        dtcList.setText(dl.toString());
        dtcList.setTextColor(ContextCompat.getColor(this,
                (Bus.milOn || !Bus.dtcs.isEmpty()) ? R.color.err : R.color.txt_dim));

        uploadState.setText("Envoi serveur : " + Prefs.describe(prefs) + " · dernier : " + Bus.lastPost);

        // les 14 dernieres lignes seulement, sans défilement automatique :
        // un saut en bas de page toutes les 10 s rendrait l'écran illisible
        int from = Math.max(0, Bus.log.size() - 14);
        StringBuilder sb = new StringBuilder();
        for (int i = from; i < Bus.log.size(); i++) sb.append(Bus.log.get(i)).append('\n');
        logView.setText(sb.toString());

        WidgetProvider.pushAll(this);
    }

    private String label(String s) {
        switch (s) {
            case "ready": return "En ligne" + (Bus.transport.isEmpty() ? "" : " · " + Bus.transport);
            case "conn": return "Connexion…";
            case "init": return "Initialisation ELM327…";
            case "err": return "Erreur";
            case "lost": return "Liaison perdue";
            default: return "Déconnecté";
        }
    }

    private void show(TextView val, TextView lbl, String key, String name, String unit) {
        Double d = Bus.values.get(key);
        if (d == null) {
            val.setText("–");
            if (val == bigValue) val.setTextSize(34f);
        } else {
            Pid.Def def = Pid.byKey(key);
            int dec = "voltage".equals(key) ? 1 : (def == null ? 0 : def.decimals);
            val.setText(dec == 0 ? String.valueOf(Math.round(d))
                    : String.format(Locale.US, "%." + dec + "f", d));
            if (val == bigValue) val.setTextSize(52f);
        }
        lbl.setText(d == null ? name : name + " (" + unit + ")");
    }

    private final java.util.Set<String> builtKeys = new java.util.HashSet<>();

    private void buildGrid() {
        List<String> keys = new ArrayList<>(Bus.values.keySet());
        keys.remove("speed"); keys.remove("rpm"); keys.remove("voltage");
        java.util.Collections.sort(keys);
        if (keys.size() == builtKeys.size() && builtKeys.containsAll(keys)) return;
        builtKeys.clear();
        grid.removeAllViews();
        gridValue.clear();
        for (String k : keys) {
            builtKeys.add(k);
            Pid.Def def = Pid.byKey(k);
            if (def == null) continue;
            View cell = getLayoutInflater().inflate(R.layout.item_gauge, grid, false);
            GridLayout.LayoutParams lp = new GridLayout.LayoutParams();
            lp.columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f);
            lp.width = 0;
            cell.setLayoutParams(lp);
            ((TextView) cell.findViewById(R.id.g_label)).setText(def.label + (def.unit.isEmpty() ? "" : " (" + def.unit + ")"));
            gridValue.put(k, (TextView) cell.findViewById(R.id.g_value));
            grid.addView(cell);
        }
    }

    private void refreshGrid() {
        for (java.util.Map.Entry<String, TextView> e : gridValue.entrySet()) {
            Double d = Bus.values.get(e.getKey());
            Pid.Def def = Pid.byKey(e.getKey());
            e.getValue().setText(d == null || def == null ? "—" : Pid.fmt(def, d));
        }
    }

    private void demo() { send(new Intent(ObdService.ACTION_DEMO)); }

    @Override protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        if (i != null && i.getBooleanExtra("demo", false)) demo();
    }

    private void toast(String s) {
        android.widget.Toast.makeText(this, s, android.widget.Toast.LENGTH_LONG).show();
    }
}