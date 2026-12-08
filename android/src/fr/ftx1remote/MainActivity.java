package fr.ftx1remote;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.media.AudioManager;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.math.BigDecimal;
import java.util.Locale;
import org.json.JSONObject;

public final class MainActivity extends Activity implements StationLink.Listener {
    private static final int BACKGROUND = Color.rgb(13, 20, 27);
    private static final int PANEL = Color.rgb(23, 35, 45);
    private static final int CONTROL = Color.rgb(32, 50, 62);
    private static final int TEXT = Color.rgb(238, 246, 249);
    private static final int MUTED = Color.rgb(157, 181, 190);
    private static final int MINT = Color.rgb(136, 232, 209);
    private static final int RED = Color.rgb(251, 153, 143);
    private static final String[] MODES = {
        "LSB", "USB", "CW-U", "FM", "AM", "RTTY-L", "CW-L", "DATA-L", "RTTY-U",
        "DATA-FM", "FM-N", "DATA-U", "AM-N", "PSK", "DATA-FM-N", "C4FM-DN", "C4FM-VW"
    };
    private static final String MODE_CODES = "123456789ABCDEFHI";
    private static final int[] STEPS = {10, 100, 1000, 5000, 12500, 25000};
    private static final int CAMERA_PERMISSION = 23;
    private static final int SCAN_STATION = 24;

    private final long[] frequencies = {0, 0};
    private final String[] modes = {"", ""};
    private final int[] meters = {0, 0};
    private StationLink link;
    private SharedPreferences preferences;
    private PairingStore pairingStore;
    private PairingProfile remembered, pendingPairing;
    private boolean connected;
    private boolean listening;
    private boolean rxAvailable;
    private boolean pttAvailable;
    private boolean pressing;
    private boolean radioBusy;
    private boolean transmitting;
    private int selected;
    private int step = 100;
    private TextView status, frequency, meterValue, secondary;
    private Button connection, access, main, sub, mode, increment, decrement, stepButton, speaker, ptt;
    private ProgressBar meter;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        preferences = getSharedPreferences("station", MODE_PRIVATE);
        pairingStore = new PairingStore(preferences);
        try {
            remembered = pairingStore.load();
        } catch (Exception exception) {
            pairingStore.clear();
        }
        setVolumeControlStream(AudioManager.STREAM_MUSIC);
        setContentView(build());
        updateControls();
    }

    private View build() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(BACKGROUND);
        // Fit content between the system bars when targeting Android 15 and later.
        scroll.setOnApplyWindowInsetsListener((view, insets) -> {
            view.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            return insets;
        });
        LinearLayout content = column();
        content.setPadding(dp(20), dp(24), dp(20), dp(20));
        scroll.addView(content);

        TextView title = label("FTX-1 Roam", 29, TEXT);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        content.addView(title);
        status = label("Hors ligne", 14, MUTED);
        add(content, status, 5);
        connection = button("Scanner le QR code", () -> {
            if (link != null) link.close("Hors ligne");
            else if (remembered != null) connect(remembered);
            else openScanner();
        });
        access = button("Accès", this::accessMenu);
        LinearLayout connectionRow = row();
        connectionRow.addView(connection, new LinearLayout.LayoutParams(0, -2, 1));
        LinearLayout.LayoutParams accessSize = new LinearLayout.LayoutParams(dp(78), -2);
        accessSize.leftMargin = dp(8);
        connectionRow.addView(access, accessSize);
        add(content, connectionRow, 14);

        LinearLayout display = column();
        display.setPadding(dp(16), dp(15), dp(16), dp(15));
        display.setBackground(shape(PANEL, 22));
        add(content, display, 18);
        LinearLayout tab = row();
        main = button("MAIN", () -> select(0));
        sub = button("SUB", () -> select(1));
        split(tab, main, sub);
        display.addView(tab);
        frequency = label("—", 41, MINT);
        frequency.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        frequency.setGravity(Gravity.CENTER);
        frequency.setSingleLine();
        frequency.setAutoSizeTextTypeUniformWithConfiguration(18, 41, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
        frequency.setContentDescription("Saisir une fréquence");
        frequency.setOnClickListener(v -> frequencyDialog());
        frequency.setBackground(background(PANEL));
        LinearLayout.LayoutParams frequencySize = new LinearLayout.LayoutParams(-1, dp(68));
        frequencySize.topMargin = dp(8);
        display.addView(frequency, frequencySize);
        secondary = label("MHz", 13, MUTED);
        secondary.setGravity(Gravity.CENTER);
        display.addView(secondary);
        LinearLayout meterRow = row();
        TextView meterLabel = label("S-mètre", 13, MUTED);
        meterRow.addView(meterLabel, new LinearLayout.LayoutParams(0, -2, 1));
        meterValue = label("—", 13, MUTED);
        meterRow.addView(meterValue);
        add(display, meterRow, 16);
        meter = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        meter.setProgressTintList(ColorStateList.valueOf(MINT));
        meter.setProgressBackgroundTintList(ColorStateList.valueOf(CONTROL));
        meter.setMax(255);
        display.addView(meter, new LinearLayout.LayoutParams(-1, dp(13)));
        mode = button("Mode", this::modeDialog);
        add(display, mode, 11);

        LinearLayout tuning = row();
        decrement = button("−", () -> tune(-step));
        increment = button("+", () -> tune(step));
        stepButton = button(stepLabel(step), this::stepDialog);
        split(tuning, decrement, stepButton, increment);
        add(content, tuning, 12);

        speaker = button("Écouter sur le téléphone", this::toggleAudio);
        add(content, speaker, 17);
        ptt = button("Maintenir pour parler", this::accessiblePtt);
        ptt.setOnTouchListener((v, event) -> {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    v.getParent().requestDisallowInterceptTouchEvent(true);
                    press();
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (event.getX() < 0 || event.getX() > v.getWidth()
                        || event.getY() < 0 || event.getY() > v.getHeight()) release();
                    return true;
                case MotionEvent.ACTION_CANCEL:
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_POINTER_DOWN:
                    release();
                    return true;
                default:
                    return true;
            }
        });
        add(content, ptt, 10);
        return scroll;
    }

    private void openScanner() {
        if (link != null) return;
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.CAMERA}, CAMERA_PERMISSION);
            return;
        }
        startActivityForResult(new Intent(this, QrScannerActivity.class), SCAN_STATION);
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grants) {
        super.onRequestPermissionsResult(requestCode, permissions, grants);
        if (requestCode == CAMERA_PERMISSION) {
            if (grants.length > 0 && grants[0] == PackageManager.PERMISSION_GRANTED) openScanner();
            else notice("Autorise la caméra dans les paramètres Android pour scanner le QR code.");
        }
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == SCAN_STATION && resultCode == RESULT_OK && data != null && link == null) {
            try {
                connect(PairingProfile.parse(data.getStringExtra(QrScannerActivity.RESULT)));
            } catch (IllegalArgumentException exception) {
                notice("QR code FTX-1 Roam invalide.");
            }
        }
    }

    private void accessMenu() {
        String[] options = remembered == null ? new String[]{"Scanner un QR code", "Saisie manuelle"}
            : new String[]{"Scanner un autre QR code", "Saisie manuelle", "Oublier le poste"};
        new AlertDialog.Builder(this).setTitle("Accès au serveur")
            .setItems(options, (dialog, selected) -> {
                if (selected == 0) openScanner();
                else if (selected == 1) connectionDialog();
                else {
                    pairingStore.clear();
                    remembered = null;
                    updateControls();
                }
            }).setNegativeButton("Annuler", null).show();
    }

    private void connect(PairingProfile profile) {
        if (link != null) return;
        pendingPairing = profile;
        link = new StationLink(profile.host, profile.port, profile.token, this);
        status.setText("Connexion…");
        status.setTextColor(MUTED);
        updateControls();
        link.start();
    }

    private void connectionDialog() {
        LinearLayout form = column();
        form.setPadding(dp(20), dp(4), dp(20), dp(8));
        EditText host = field("Adresse IPv4 ou nom Tailscale", InputType.TYPE_CLASS_TEXT
            | InputType.TYPE_TEXT_VARIATION_URI, preferences.getString("host", ""));
        EditText port = field("Port", InputType.TYPE_CLASS_NUMBER, preferences.getString("port", "8751"));
        EditText token = field("Code privé", InputType.TYPE_CLASS_TEXT
            | InputType.TYPE_TEXT_VARIATION_PASSWORD, "");
        form.addView(host);
        form.addView(port);
        form.addView(token);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("Serveur Windows").setView(form)
            .setNegativeButton("Annuler", null).setPositiveButton("Connecter", null).create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String address = host.getText().toString().trim();
            String secret = token.getText().toString().trim();
            int number;
            try {
                number = Integer.parseInt(port.getText().toString());
                if (number < 1 || number > 65535) throw new NumberFormatException();
            } catch (NumberFormatException exception) {
                port.setError("Port entre 1 et 65535");
                return;
            }
            if (!address.matches("[A-Za-z0-9][A-Za-z0-9.-]{0,252}")) {
                host.setError("Adresse ou nom Tailscale attendu");
                return;
            }
            if (!secret.matches("[!-~]{24,256}")) {
                token.setError("Vérifie le code dans station.json");
                return;
            }
            connect(new PairingProfile(address, number, secret));
            dialog.dismiss();
        }));
        dialog.show();
    }

    private void select(int receiver) {
        selected = receiver;
        updateControls();
    }

    private void frequencyDialog() {
        if (!canTune()) return;
        EditText input = field("Fréquence en MHz", InputType.TYPE_CLASS_NUMBER
            | InputType.TYPE_NUMBER_FLAG_DECIMAL,
            String.format(Locale.ROOT, "%.6f", frequencies[selected] / 1e6));
        input.selectAll();
        LinearLayout form = column();
        form.setPadding(dp(20), dp(4), dp(20), dp(8));
        form.addView(input);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("Fréquence en MHz").setView(form)
            .setNegativeButton("Annuler", null).setPositiveButton("Régler", null).create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            try {
                long hz = new BigDecimal(input.getText().toString().trim().replace(',', '.'))
                    .movePointRight(6).longValueExact();
                if (hz < 30000 || hz > 470000000) throw new NumberFormatException();
                send("frequency", hz);
                dialog.dismiss();
            } catch (ArithmeticException | NumberFormatException exception) {
                input.setError("Entre 0,030000 et 470,000000 MHz");
            }
        }));
        dialog.show();
    }

    private void modeDialog() {
        if (!canTune()) return;
        new AlertDialog.Builder(this).setTitle("Mode de réception").setSingleChoiceItems(
            MODES, MODE_CODES.indexOf(modes[selected]), (dialog, position) -> {
                send("mode", String.valueOf(MODE_CODES.charAt(position)));
                dialog.dismiss();
            }).setNegativeButton("Annuler", null).show();
    }

    private void stepDialog() {
        String[] choices = new String[STEPS.length];
        for (int i = 0; i < STEPS.length; i++) choices[i] = stepLabel(STEPS[i]);
        new AlertDialog.Builder(this).setTitle("Pas d’accord").setItems(choices, (dialog, index) -> {
            step = STEPS[index];
            stepButton.setText(choices[index]);
        }).show();
    }

    private String stepLabel(int hz) {
        return hz < 1000 ? hz + " Hz" : BigDecimal.valueOf(hz, 3).stripTrailingZeros()
            .toPlainString().replace('.', ',') + " kHz";
    }

    private void tune(int delta) {
        if (canTune()) send("frequency", Math.max(30000, Math.min(470000000, frequencies[selected] + delta)));
    }

    private boolean canTune() {
        return connected && frequencies[selected] > 0 && !pressing && !radioBusy && !transmitting;
    }

    private void send(String command, Object value) {
        if (canTune() && !link.command(StationLink.message(command,
            "vfo", selected == 0 ? "A" : "B", "value", value))) {
            notice("Attends la réponse du poste.");
        }
    }

    private void toggleAudio() {
        if (connected && link.listen(!listening)) {
            listening = !listening;
            updateControls();
        }
    }

    private void accessiblePtt() {
        notice("Garde le bouton enfoncé pour parler.");
    }

    private void press() {
        if (!connected || !pttAvailable || transmitting || radioBusy || selected != 0) return;
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 22);
            return;
        }
        if (link.press()) {
            pressing = true;
            updateControls();
        }
    }

    private void release() {
        if (link != null) link.release();
        pressing = false;
        updateControls();
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (!focused && ptt != null) release();
    }

    @Override protected void onStop() {
        super.onStop();
        if (link != null) link.close("Hors ligne");
    }

    @Override public void message(StationLink source, JSONObject message) {
        runOnUiThread(() -> {
            if (source != link) return;
            switch (message.optString("type")) {
                case "hello":
                    connected = true;
                    if (pendingPairing != null && pendingPairing != remembered) {
                        remembered = pendingPairing;
                        try {
                            pairingStore.save(remembered);
                            preferences.edit().putString("host", remembered.host)
                                .putString("port", Integer.toString(remembered.port)).apply();
                        } catch (Exception exception) {
                            notice("L’accès a été accepté. Android n’a pas pu mémoriser le poste.");
                        }
                    }
                    pendingPairing = null;
                    pttAvailable = message.optBoolean("tx_available");
                    rxAvailable = message.optBoolean("rx_available");
                    getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                    status.setText(message.optBoolean("demo") ? "Simulation · connecté" : "FTX-1 · connecté");
                    status.setTextColor(MINT);
                    break;
                case "state":
                    radioBusy = false;
                    transmitting = false;
                    pttAvailable = message.optBoolean("tx_available");
                    rxAvailable = message.optBoolean("rx_available");
                    if (!rxAvailable) listening = false;
                    JSONObject vfos = message.optJSONObject("vfos");
                    if (vfos != null) {
                        readState(vfos.optJSONObject("A"), 0);
                        readState(vfos.optJSONObject("B"), 1);
                    }
                    break;
                case "busy":
                    radioBusy = !message.optBoolean("owned");
                    break;
                case "tx":
                    transmitting = message.optBoolean("active");
                    if (!transmitting) release();
                    if (message.has("notice")) notice(message.optString("notice"));
                    break;
                case "audio_error":
                    listening = false;
                    notice(message.optString("message"));
                    break;
                case "error":
                case "tx_error":
                    release();
                    notice(message.optString("message"));
                    break;
                case "mic_stopped":
                    pressing = false;
                    break;
                default:
                    break;
            }
            updateControls();
        });
    }

    private void readState(JSONObject state, int index) {
        if (state == null) return;
        frequencies[index] = state.optLong("hz");
        modes[index] = state.optString("mode");
        meters[index] = state.optInt("meter", -1);
    }

    @Override public void closed(StationLink source, String reason) {
        runOnUiThread(() -> {
            if (source != link) return;
            link = null;
            pendingPairing = null;
            connected = listening = rxAvailable = pttAvailable = pressing = transmitting = radioBusy = false;
            getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            frequencies[0] = frequencies[1] = 0;
            status.setText(reason);
            status.setTextColor(MUTED);
            updateControls();
        });
    }

    private void updateControls() {
        connection.setText(connected ? "Déconnecter" : link != null ? "Annuler la connexion"
            : remembered != null ? "Reconnecter" : "Scanner le QR code");
        access.setEnabled(link == null);
        access.setAlpha(link == null ? 1f : .45f);
        long hz = frequencies[selected];
        frequency.setText(hz == 0 ? "—" : String.format(Locale.ROOT, "%d.%03d %03d",
            hz / 1000000, hz / 1000 % 1000, hz % 1000));
        frequency.setEnabled(canTune());
        secondary.setText(hz == 0 ? "MHz" : "MHz · toucher pour saisir");
        boolean signal = hz > 0 && meters[selected] >= 0 && !radioBusy && !transmitting;
        meter.setProgress(signal ? meters[selected] : 0);
        meterValue.setText(signal ? meters[selected] + " / 255" : "—");
        main.setBackground(background(selected == 0 ? MINT : CONTROL));
        main.setTextColor(selected == 0 ? BACKGROUND : TEXT);
        sub.setBackground(background(selected == 1 ? MINT : CONTROL));
        sub.setTextColor(selected == 1 ? BACKGROUND : TEXT);
        main.setEnabled(!pressing && !transmitting);
        sub.setEnabled(!pressing && !transmitting);
        int index = modes[selected].isEmpty() ? -1 : MODE_CODES.indexOf(modes[selected]);
        mode.setText(index >= 0 && hz > 0 ? MODES[index] + "  ▾" : "Mode");
        for (Button button : new Button[]{mode, decrement, increment}) {
            button.setEnabled(canTune());
            button.setAlpha(canTune() ? 1f : .45f);
        }
        speaker.setEnabled(connected && rxAvailable);
        speaker.setAlpha(speaker.isEnabled() ? 1f : .45f);
        if (connected && !rxAvailable) speaker.setText("Entrée audio Windows indisponible");
        else speaker.setText(listening ? "Couper l’écoute" : "Écouter sur le téléphone");
        boolean readyForVoice = connected && pttAvailable && selected == 0 && hz > 0
            && !radioBusy && !modes[0].isEmpty() && "1245BD".contains(modes[0]);
        ptt.setEnabled(readyForVoice || pressing || transmitting);
        ptt.setAlpha(ptt.isEnabled() ? 1f : .55f);
        ptt.setBackground(background(transmitting ? RED : MINT));
        ptt.setTextColor(BACKGROUND);
        if (transmitting) ptt.setText("ÉMISSION · relâcher pour couper");
        else if (pressing) ptt.setText("Activation…");
        else if (radioBusy) ptt.setText("Poste en émission locale");
        else if (connected && !pttAvailable) ptt.setText("PTT désactivé sur le serveur");
        else if (selected == 1) ptt.setText("PTT vocal sur MAIN");
        else if (connected && !readyForVoice) ptt.setText("PTT en SSB, AM ou FM");
        else ptt.setText("Maintenir pour parler");
    }

    private void notice(String message) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
    }

    private EditText field(String hint, int type, String initial) {
        EditText field = new EditText(this);
        field.setSingleLine(true);
        field.setHint(hint);
        field.setInputType(type);
        field.setText(initial);
        return field;
    }

    private LinearLayout column() {
        LinearLayout view = new LinearLayout(this);
        view.setOrientation(LinearLayout.VERTICAL);
        return view;
    }

    private LinearLayout row() {
        LinearLayout view = new LinearLayout(this);
        view.setGravity(Gravity.CENTER_VERTICAL);
        return view;
    }

    private void add(LinearLayout parent, View child, int margin) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(margin);
        parent.addView(child, params);
    }

    private void split(LinearLayout parent, View... children) {
        for (int i = 0; i < children.length; i++) {
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, -2, 1);
            if (i > 0) params.leftMargin = dp(8);
            parent.addView(children[i], params);
        }
    }

    private TextView label(String text, int size, int color) {
        TextView label = new TextView(this);
        label.setText(text);
        label.setTextSize(size);
        label.setTextColor(color);
        return label;
    }

    private Button button(String text, Runnable click) {
        Button button = new Button(this);
        button.setAllCaps(false);
        button.setMinHeight(dp(48));
        button.setMinimumHeight(dp(48));
        button.setText(text);
        button.setTextSize(15);
        button.setTextColor(TEXT);
        button.setBackground(background(CONTROL));
        button.setOnClickListener(v -> click.run());
        return button;
    }

    private RippleDrawable background(int color) {
        return new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), shape(color, 12), null);
    }

    private GradientDrawable shape(int color, int radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(radius));
        return shape;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
