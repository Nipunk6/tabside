package app.tabside;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.InputType;
import android.util.Base64;
import android.util.DisplayMetrics;
import android.view.Choreographer;
import android.view.Display;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Tabside on the tablet: shows the Mac's picture and sends it touches, pen strokes and keys. */
public final class Main extends Activity implements Link.Listener, Gestures.Host, SurfaceHolder.Callback {
    private final Handler main = new Handler(Looper.getMainLooper());
    private SharedPreferences prefs;
    private Ui ui;
    private Link link;
    private Video video;
    private Gestures gestures;
    private Discover discover;
    private WifiManager.WifiLock wifi;

    private FrameLayout root, world;
    private SurfaceView picture;
    private Stage stage;
    private View grip;
    private Bar bar;
    private TypeBox typing;
    private LinearLayout cover, found, askBox;
    private TextView title, text, go, note, stats;
    private EditText address, codeBox;
    private FrameLayout panel, editor;
    private HorizontalScrollView keys;
    private LinearLayout keyRow;

    private String state = "start";
    private Map<String, Object> mac = new LinkedHashMap<>();
    private volatile int screenW, screenH;
    private int cfgW, cfgH, ime;
    private float rtt;
    private final Map<String, Boolean> mods = new LinkedHashMap<>();
    private final Map<String, Object[]> macs = new LinkedHashMap<>();       // name -> host, port

    // ---------- life ----------

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = getSharedPreferences("tabside", MODE_PRIVATE);
        ui = new Ui(this);
        for (String m : new String[] {"ctrl", "alt", "meta", "shift"}) mods.put(m, false);
        gestures = new Gestures(this);
        gestures.mouseMode = prefs.getBoolean("mouse", false);
        gestures.penButton = prefs.getInt("penButton", Gestures.RIGHT_CLICK);
        link = new Link(this);
        video = new Video(new Video.Listener() {
            @Override public void ack(int id, long held) { link.send(Json.of("t", "ack", "id", id, "h", held)); }
            @Override public void needKey() { link.send(Json.of("t", "idr")); }
        });
        discover = new Discover(this, main, this::foundMac);

        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        WindowManager.LayoutParams p = getWindow().getAttributes();
        @SuppressWarnings("deprecation") Display d = getWindowManager().getDefaultDisplay();
        for (Display.Mode m : d.getSupportedModes()) p.preferredRefreshRate = Math.max(p.preferredRefreshRate, m.getRefreshRate());
        getWindow().setAttributes(p);

        WifiManager w = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        if (w != null) {        // stops Wi-Fi from napping between frames; a browser cannot ask for this
            wifi = w.createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "tabside");
            wifi.setReferenceCounted(false);
        }
        build();
        pairFrom(getIntent());
        tick();
    }

    @Override protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        if (pairFrom(i)) connect();
    }

    /** tabside://pair?h=address&p=port&k=code, from the QR page or over the cable. */
    private boolean pairFrom(Intent i) {
        Uri u = i == null ? null : i.getData();
        if (u == null || !"tabside".equals(u.getScheme()) || u.isOpaque()) return false;
        String h = u.getQueryParameter("h"), p = u.getQueryParameter("p"), k = u.getQueryParameter("k");
        if (h == null || k == null || !h.matches("[A-Za-z0-9.-]{1,120}")) return false;
        // The cable shows up as "localhost". Keep the Wi-Fi address as well, for when it is unplugged.
        if (h.equals("localhost")) prefs.edit().putBoolean("cable", true).putInt("port", number(p)).putString("code", Link.cleanCode(k)).apply();
        else save(h, number(p), Link.cleanCode(k));
        return true;
    }

    private static int number(String s) {
        try { int n = Integer.parseInt(s == null ? "" : s.trim()); return n > 0 && n < 65536 ? n : 8787; } catch (NumberFormatException e) { return 8787; }
    }

    private void save(String host, int port, String code) {
        if (!host.equals(prefs.getString("host", ""))) prefs.edit().remove("mac").apply();
        prefs.edit().putString("host", host).putInt("port", port).putString("code", code).apply();
    }

    private void connect() {
        String code = prefs.getString("code", "");
        List<String> hosts = new ArrayList<>();
        if (prefs.getBoolean("cable", false)) hosts.add("localhost");       // refused at once when no cable is in
        if (prefs.contains("host")) hosts.add(prefs.getString("host", ""));
        if (code.length() == 12 && !hosts.isEmpty()) link.connect(prefs.getInt("port", 8787), code, hosts.toArray(new String[0]));
        paint();
    }

    @Override protected void onStart() {
        super.onStart();
        @SuppressWarnings("deprecation") Display d = getWindowManager().getDefaultDisplay();
        DisplayMetrics m = new DisplayMetrics();
        d.getRealMetrics(m);
        screenW = Math.max(m.widthPixels, m.heightPixels);
        screenH = Math.min(m.widthPixels, m.heightPixels);
        if (wifi != null) wifi.acquire();
        connect();
    }

    @Override protected void onStop() {
        super.onStop();
        gestures.drop();
        bar.release();
        link.stop();
        discover.stop();
        if (wifi != null) wifi.release();
        state = "connecting";
        cfgW = 0;
        pinned = false;         // once out of sight we are not pinned any more, however that came about
    }

    @Override protected void onDestroy() { super.onDestroy(); main.removeCallbacksAndMessages(null); video.close(); }

    @Override public void onWindowFocusChanged(boolean has) { super.onWindowFocusChanged(has); if (has) { fullScreen(); applyGuard(); } }

    @SuppressWarnings("deprecation")
    private void fullScreen() {
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            WindowInsetsController c = getWindow().getInsetsController();
            if (c != null) {
                c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                c.hide(WindowInsets.Type.systemBars());
            }
        } else getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
            | View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
    }

    @Override public void surfaceCreated(SurfaceHolder h) { video.setSurface(h.getSurface()); }
    @Override public void surfaceChanged(SurfaceHolder h, int f, int w, int hh) { }
    @Override public void surfaceDestroyed(SurfaceHolder h) { video.setSurface(null); }

    // ---------- the link (background threads) ----------

    @Override public Map<String, Object> hello() { return Json.of("w", screenW, "h", screenH, "player", "app"); }
    @Override public void onFrame(int id, boolean key, byte[] b, int off, int len) { video.frame(id, key, b, off, len); }

    @Override public void onState(String s) {
        main.post(() -> {
            if (s.equals("connecting") && state.equals("offline")) return;      // keep saying so instead of flickering
            state = s;
            if (!s.equals("open")) { cfgW = 0; gestures.drop(); }
            else {
                learnName();
                discover.start();       // only to learn the Mac's name, so it can be found again at another address
            }
            if (s.equals("offline")) discover.start();
            paint();
        });
    }

    @Override public void onMessage(Map<String, Object> m) {
        String t = Json.str(m.get("t"), "");
        if (t.equals("config")) {
            int w = (int) Json.num(m.get("w"), 0), h = (int) Json.num(m.get("h"), 0);
            byte[] record = Base64.decode(Json.str(m.get("avcc"), ""), Base64.DEFAULT);
            if (w < 16 || h < 16 || record.length < 12) return;
            video.config(w, h, record);
            main.post(() -> { cfgW = w; cfgH = h; layoutPicture(); paint(); });
        } else if (t.equals("hit")) main.post(() -> gestures.hit((int) Json.num(m.get("i"), -1), Boolean.TRUE.equals(m.get("drag"))));
        else if (t.equals("pong")) { float d = (float) (SystemClock.uptimeMillis() - Json.num(m.get("at"), 0)); main.post(() -> rtt = d); }
        else if (t.equals("state")) main.post(() -> { mac = m; paint(); });
    }

    // ---------- gestures ----------

    @Override public void send(Map<String, Object> m) { if (cfgW > 0) link.send(m); }
    @Override public Object later(Runnable r, long ms) { main.postDelayed(r, ms); return r; }
    @Override public void cancel(Object token) { if (token != null) main.removeCallbacks((Runnable) token); }
    @Override public void frame(Gestures.Frame r) { Choreographer.getInstance().postFrameCallback(ns -> r.at(ns / 1e6)); }
    @Override public void spot(float x, float y, int s) { stage.spot(x, y, s); }
    @Override public void pen(float x, float y, int s) { stage.pen(x, y, s); }
    @Override public void stolen(int fingers) {
        if (++stolen > 1 && !prefs.getBoolean("toldStolen", false)) { tellStolen = true; paint(); }
    }

    // ---------- keeping the tablet's own gestures out ----------

    private int stolen;
    private boolean tellStolen, pinned;

    private boolean guard() { return prefs.getBoolean("guard", true); }

    /**
     * Pinning is Android's way of holding a screen in place: no switching apps, no home, no notifications. A secure
     * window cannot be captured, so a screenshot gesture has nothing to take.
     */
    private void applyGuard() {
        // Once pinned, stay so through short connection drops: Android asks for confirmation every time.
        boolean want = guard() && (pinned || (state.equals("open") && cfgW > 0));
        if (want) getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE); else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_SECURE);
        if (want == pinned || !hasWindowFocus()) return;
        pinned = want;
        try { if (want) startLockTask(); else stopLockTask(); } catch (RuntimeException e) { android.util.Log.w("Tabside", "pinning", e); }
    }

    private void leave() {
        closeSheets();
        if (pinned) try { stopLockTask(); } catch (RuntimeException ignored) { }
        pinned = false;
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_SECURE);
        moveTaskToBack(true);
    }

    // ---------- finding the Mac ----------

    private void foundMac(String name, String host, int port) {
        macs.put(name, new Object[] {host, port});
        learnName();
        // The Mac we know has moved to another address: follow it.
        if (!state.equals("open") && name.equals(prefs.getString("mac", null)) && !host.equals(prefs.getString("host", ""))) {
            prefs.edit().putString("host", host).putInt("port", port).apply();
            connect();
        }
        paint();
    }

    private void learnName() {
        if (!state.equals("open")) return;
        for (Map.Entry<String, Object[]> e : macs.entrySet())
            if (e.getValue()[0].equals(link.via())) { prefs.edit().putString("mac", e.getKey()).apply(); discover.stop(); return; }
    }

    // ---------- building the screen ----------

    private static FrameLayout.LayoutParams at(int w, int h, int gravity) { return new FrameLayout.LayoutParams(w, h, gravity); }

    @SuppressLint("ClickableViewAccessibility")
    private void build() {
        root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        world = new FrameLayout(this);
        picture = new SurfaceView(this);
        picture.getHolder().addCallback(this);
        stage = new Stage(this, gestures);
        world.addView(picture, at(Ui.FILL, Ui.FILL, Gravity.CENTER));
        world.addView(stage, at(Ui.FILL, Ui.FILL, Gravity.CENTER));
        root.addView(world, at(Ui.FILL, Ui.FILL, Gravity.CENTER));
        stage.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> { if (r - l != or - ol || b - t != ob - ot) main.post(this::layoutPicture); });

        typing = new TypeBox(this, new TypeBox.Out() {
            @Override public void text(String s) { link.send(withMods(Json.of("t", "x", "text", s))); clearMods(); }
            @Override public void press(String key) { Main.this.press(key); }
            @Override public boolean hard(KeyEvent e) { return hardKey(e); }
        });
        root.addView(typing, at(1, 1, Gravity.TOP | Gravity.LEFT));

        FrameLayout handle = new FrameLayout(this);
        View line = new View(this);
        line.setBackground(ui.box(0xA0FFFFFF, 3, 0x60000000));
        FrameLayout.LayoutParams lp = at(ui.px(6), ui.px(56), Gravity.CENTER_VERTICAL | Gravity.LEFT);
        lp.leftMargin = ui.px(6);
        handle.addView(line, lp);
        handle.setContentDescription("Controls");
        handle.setOnClickListener(v -> togglePanel());
        grip = handle;
        root.addView(grip, at(ui.px(36), ui.px(96), Gravity.CENTER_VERTICAL | Gravity.LEFT));

        bar = new Bar(this, ui, m -> link.send(m), prefs);
        bar.setVisibility(View.GONE);
        root.addView(bar, at(Ui.WRAP, Ui.WRAP, Gravity.TOP | Gravity.RIGHT));

        keyRow = ui.stack(false);
        keyRow.setPadding(ui.px(8), ui.px(8), ui.px(8), ui.px(8));
        keys = new HorizontalScrollView(this);
        keys.setBackgroundColor(0xEB12151B);
        keys.setFillViewport(true);
        keys.addView(keyRow, new FrameLayout.LayoutParams(Ui.FILL, Ui.WRAP));
        keys.setVisibility(View.GONE);
        root.addView(keys, at(Ui.FILL, Ui.WRAP, Gravity.TOP));

        note = ui.text("", 15, Ui.TEXT);
        note.setBackground(ui.box(Ui.PANEL, 12, Ui.LINE));
        note.setPadding(ui.px(18), ui.px(12), ui.px(18), ui.px(12));
        note.setVisibility(View.GONE);
        FrameLayout.LayoutParams np = at(Ui.WRAP, Ui.WRAP, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        np.bottomMargin = ui.px(24);
        np.leftMargin = np.rightMargin = ui.px(120);
        root.addView(note, np);

        panel = sheet(344, Gravity.CENTER_VERTICAL | Gravity.LEFT, 0);
        editor = sheet(620, Gravity.CENTER, 0xB80A0C10);
        buildCover();
        setContentView(root);

        root.setOnApplyWindowInsetsListener((v, insets) -> {
            @SuppressWarnings("deprecation") int below = Build.VERSION.SDK_INT >= 30 ? insets.getInsets(WindowInsets.Type.ime()).bottom : insets.getSystemWindowInsetBottom();
            ime = below;
            // Slide the picture up when the keyboard would cover the spot being typed in.
            float y = gestures.lastY * root.getHeight(), room = (root.getHeight() - ime) * 0.6f;
            world.animate().translationY(ime > ui.px(80) && keys.getVisibility() == View.VISIBLE && y > room ? -Math.min(ime, y - room) : 0).setDuration(150);
            return insets;
        });
    }

    /** A dark box that scrolls if it has to, closed by touching outside it. */
    private FrameLayout sheet(int width, int gravity, int shade) {
        FrameLayout around = new FrameLayout(this);
        around.setBackgroundColor(shade);
        around.setOnClickListener(v -> closeSheets());
        ScrollView s = new ScrollView(this);
        s.setBackground(ui.box(Ui.PANEL, 16, Ui.LINE));
        s.setClickable(true);
        FrameLayout.LayoutParams p = at(ui.px(width), Ui.WRAP, gravity);
        p.setMargins(ui.px(16), ui.px(12), ui.px(16), ui.px(12));
        around.addView(s, p);
        around.setVisibility(View.GONE);
        root.addView(around, at(Ui.FILL, Ui.FILL, Gravity.CENTER));
        return around;
    }

    private void fill(FrameLayout sheet, View content) {
        ScrollView s = (ScrollView) sheet.getChildAt(0);
        int y = s.getScrollY();
        s.removeAllViews();
        s.addView(content);
        s.post(() -> s.scrollTo(0, y));
    }

    private EditText field(String hint, boolean number) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setHintTextColor(0xFF7C8796);
        e.setTextColor(Ui.TEXT);
        e.setTextSize(18);
        e.setSingleLine(true);
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS | (number ? InputType.TYPE_TEXT_VARIATION_URI : InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS));
        e.setBackground(ui.box(Ui.PANEL, 10, Ui.LINE));
        e.setPadding(ui.px(14), 0, ui.px(14), 0);
        e.setMinHeight(ui.px(54));
        return e;
    }

    private void buildCover() {
        cover = ui.stack(true);
        title = ui.text("", 28, Ui.TEXT);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        text = ui.text("", 16, Ui.SOFT);
        text.setLineSpacing(0, 1.2f);
        askBox = ui.stack(true);
        found = ui.stack(true);
        address = field("Address, like 192.168.1.4:8787", true);
        codeBox = field("Code, like XXXX-XXXX-XXXX", false);
        askBox.addView(found, ui.at(Ui.FILL, Ui.WRAP, 0, 0, 0));
        askBox.addView(address, ui.at(Ui.FILL, Ui.WRAP, 0, 0, 12));
        askBox.addView(codeBox, ui.at(Ui.FILL, Ui.WRAP, 0, 0, 12));
        go = ui.strong("", this::coverPressed);
        cover.addView(title);
        cover.addView(text, ui.at(Ui.FILL, Ui.WRAP, 0, 0, 8));
        cover.addView(askBox, ui.at(Ui.FILL, Ui.WRAP, 0, 0, 16));
        cover.addView(go, ui.at(Ui.WRAP, Ui.WRAP, 0, 0, 20));
        cover.addView(ui.button("Use another Mac or code", 15, () -> { link.stop(); state = "start"; discover.start(); paint(); }), ui.at(Ui.WRAP, Ui.WRAP, 0, 0, 12));
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(Ui.BG);
        scroll.setClickable(true);
        FrameLayout middle = new FrameLayout(this);
        middle.addView(cover, at(ui.px(460), Ui.WRAP, Gravity.CENTER));
        scroll.addView(middle, new FrameLayout.LayoutParams(Ui.FILL, Ui.WRAP));
        root.addView(scroll, at(Ui.FILL, Ui.FILL, Gravity.CENTER));
    }

    private View coverBox() { return (View) cover.getParent().getParent(); }

    private void coverPressed() {
        if (askBox.getVisibility() == View.VISIBLE) {
            String where = address.getText().toString().trim().replaceFirst("^[a-z]+://", "").replaceFirst("/.*$", ""), code = Link.cleanCode(codeBox.getText().toString());
            int colon = where.indexOf(':');
            String host = colon < 0 ? where : where.substring(0, colon);
            if (!host.matches("[A-Za-z0-9.-]{1,120}")) { text.setText("Enter the address from the Tabside window on your Mac."); return; }
            if (code.length() != 12) { text.setText("The code has 12 letters and numbers."); return; }
            save(host, number(colon < 0 ? null : where.substring(colon + 1)), code);
            hideKeyboard(codeBox);
        }
        connect();
    }

    // ---------- painting ----------

    private void layoutPicture() {
        int w = stage.getWidth(), h = stage.getHeight();
        if (w == 0 || h == 0 || cfgW == 0) return;
        float k = Math.min((float) w / cfgW, (float) h / cfgH);
        // Within a pixel or two of the full screen, fill it: the edges were only lost to rounding.
        int pw = Math.round(cfgW * k), ph = Math.round(cfgH * k);
        if (w - pw < 4) pw = w;
        if (h - ph < 4) ph = h;
        FrameLayout.LayoutParams p = (FrameLayout.LayoutParams) picture.getLayoutParams();
        if (p.width != pw || p.height != ph) { p.width = pw; p.height = ph; picture.setLayoutParams(p); }
        gestures.left = (w - pw) / 2f / ui.dp;
        gestures.top = (h - ph) / 2f / ui.dp;
        gestures.width = pw / ui.dp;
        gestures.height = ph / ui.dp;
    }

    private void paint() {
        String problem = Json.str(mac.get("problem"), null);
        boolean open = state.equals("open"), live = open && cfgW > 0 && problem == null, ask = state.equals("start") || state.equals("badcode");
        String a, b, c = null;
        switch (state) {
            case "start": a = "Connect to your Mac"; b = "Scan the QR code in the Tabside window on your Mac and choose “Open in the Tabside app”, or fill in what is shown there."; c = "Connect"; break;
            case "badcode": a = "That code didn’t work"; b = "Check the code in the Tabside window on your Mac and try again."; c = "Connect"; break;
            case "locked": a = "Too many tries"; b = "Waiting half a minute, then trying again."; break;
            case "replaced": a = "Another device took over"; b = "Your Mac is now using a different tablet or a browser tab."; c = "Use this one"; break;
            case "stopped": a = "Disconnected"; b = "The display was turned off from your Mac."; c = "Reconnect"; break;
            case "offline": a = "Can’t reach your Mac"; b = "Make sure Tabside is open on the Mac and both are on the same Wi-Fi. This keeps trying by itself."; break;
            case "open": a = problem == null ? "Starting the display…" : "Your Mac needs a moment"; b = problem == null ? "This takes a second or two." : problem; break;
            default: a = "Connecting…"; b = "Looking for your Mac.";
        }
        title.setText(a);
        text.setText(b);
        go.setText(c == null ? "" : c);
        go.setVisibility(c == null ? View.GONE : View.VISIBLE);
        askBox.setVisibility(ask ? View.VISIBLE : View.GONE);
        cover.getChildAt(cover.getChildCount() - 1).setVisibility(ask || open ? View.GONE : View.VISIBLE);
        if (ask) {
            discover.start();
            if (address.length() == 0 && prefs.contains("host")) address.setText(String.format(Locale.ROOT, "%s:%d", prefs.getString("host", ""), prefs.getInt("port", 8787)));
            found.removeAllViews();
            for (Map.Entry<String, Object[]> e : macs.entrySet())
                found.addView(ui.button(e.getKey(), 16, () -> { address.setText(String.format(Locale.ROOT, "%s:%d", e.getValue()[0], (Integer) e.getValue()[1])); codeBox.requestFocus(); }), ui.at(Ui.FILL, Ui.WRAP, 0, 0, 8));
        }
        coverBox().setVisibility(live ? View.GONE : View.VISIBLE);
        grip.setVisibility(live ? View.VISIBLE : View.GONE);
        if (!live) { closeSheets(); showKeys(false); }

        boolean barOn = live && prefs.getBoolean("bar", false) && mac.get("bar") instanceof String;
        if (!barOn) bar.release();
        bar.setVisibility(barOn ? View.VISIBLE : View.GONE);
        if (barOn) bar.show((String) mac.get("bar"));
        if (panel.getVisibility() == View.VISIBLE) paintPanel();
        if (editor.getVisibility() == View.VISIBLE) paintEditor();
        boolean off = live && Boolean.FALSE.equals(mac.get("input"));
        note.setText(off ? "Touch is off: allow Tabside under Accessibility on your Mac."
            : "The tablet is also using your three-finger swipes. Use four fingers instead, or tap here to look for its three-finger gestures in Settings and turn them off.");
        note.setOnClickListener(v -> {
            if (!tellStolen) return;
            tellStolen = false;
            prefs.edit().putBoolean("toldStolen", true).apply();
            if (pinned) try { stopLockTask(); } catch (RuntimeException ignored) { }
            pinned = false;
            try { startActivity(new Intent(Settings.ACTION_SETTINGS)); } catch (RuntimeException ignored) { }
            paint();
        });
        note.setVisibility(off || (live && tellStolen) ? View.VISIBLE : View.GONE);
        applyGuard();
    }

    private void closeSheets() { panel.setVisibility(View.GONE); editor.setVisibility(View.GONE); stats = null; }

    private void togglePanel() {
        boolean show = panel.getVisibility() != View.VISIBLE;
        closeSheets();
        if (show) { panel.setVisibility(View.VISIBLE); paintPanel(); }
    }

    private void heading(LinearLayout to, String s) { to.addView(ui.text(s, 14, Ui.SOFT), ui.at(Ui.WRAP, Ui.WRAP, 0, 0, to.getChildCount() == 0 ? 0 : 16)); }

    /** Shows the choice at once; the Mac confirms it with a fresh state a moment later. */
    private void choose(String t, String key, Object value) {
        link.send(Json.of("t", t, "v", value));
        mac.put(key, value instanceof Integer ? (Object) Double.valueOf((Integer) value) : value);
        paintPanel();
    }

    private void paintPanel() {
        LinearLayout l = ui.stack(true);
        l.setPadding(ui.px(16), ui.px(16), ui.px(16), ui.px(16));
        String show = Json.str(mac.get("show"), null);
        if (show != null) {
            heading(l, "Tablet shows");
            l.addView(ui.choices(show, v -> choose("show", "show", v), "Mirror", "mirror", "Extend", "extend"), ui.at(Ui.FILL, Ui.WRAP, 0, 0, 8));
        }
        if ("extend".equals(show) && mac.get("sizes") instanceof List && !((List<?>) mac.get("sizes")).isEmpty()) {
            heading(l, "Resolution, from larger text to more space");
            int now = (int) Json.num(mac.get("size"), 0), i = 0;
            LinearLayout row = null;
            for (Object o : (List<?>) mac.get("sizes")) {
                if (!(o instanceof Map)) continue;
                int w = (int) Json.num(((Map<?, ?>) o).get("w"), 0), h = (int) Json.num(((Map<?, ?>) o).get("h"), 0);
                if (i++ % 3 == 0) { row = ui.stack(false); l.addView(row, ui.at(Ui.FILL, Ui.WRAP, 0, 0, i == 1 ? 8 : 6)); }
                TextView b = ui.button(w + " × " + h, 14, () -> choose("res", "size", w));
                b.setPadding(0, 0, 0, 0);
                if (w == now) ui.paint(b, Ui.GO, Ui.ON_GO);
                row.addView(b, ui.at(0, Ui.WRAP, 1, i % 3 == 1 ? 0 : 6, 0));
            }
        }
        heading(l, "Quality");
        l.addView(ui.choices(String.valueOf((int) Json.num(mac.get("quality"), 1)), v -> choose("quality", "quality", Integer.valueOf(v)), "Sharp", "0", "Balanced", "1", "Fast", "2"), ui.at(Ui.FILL, Ui.WRAP, 0, 0, 8));
        heading(l, "One finger works like");
        l.addView(ui.choices(gestures.mouseMode ? "mouse" : "touch", v -> {
            gestures.mouseMode = v.equals("mouse");
            prefs.edit().putBoolean("mouse", gestures.mouseMode).apply();
            paintPanel();
        }, "A touch screen", "touch", "A mouse", "mouse"), ui.at(Ui.FILL, Ui.WRAP, 0, 0, 8));
        heading(l, "Pen button");
        l.addView(ui.choices(String.valueOf(gestures.penButton), v -> {
            gestures.penButton = Integer.parseInt(v);
            prefs.edit().putInt("penButton", gestures.penButton).apply();
            paintPanel();
        }, "Right click", "0", "Eraser", "1", "Pan", "2"), ui.at(Ui.FILL, Ui.WRAP, 0, 0, 8));
        heading(l, "The tablet’s own gestures");
        l.addView(ui.choices(guard() ? "off" : "on", v -> {
            prefs.edit().putBoolean("guard", v.equals("off")).apply();
            paint();
        }, "Blocked", "off", "Allowed", "on"), ui.at(Ui.FILL, Ui.WRAP, 0, 0, 8));
        LinearLayout r = ui.stack(false);
        boolean on = prefs.getBoolean("bar", false);
        r.addView(ui.button(on ? "Hide pen bar" : "Show pen bar", 15, () -> { prefs.edit().putBoolean("bar", !on).apply(); closeSheets(); paint(); }), ui.at(0, Ui.WRAP, 1, 0, 0));
        r.addView(ui.button("Edit pen bar", 15, () -> {
            if (!(mac.get("app") instanceof String)) return;
            editing = (String) mac.get("app");
            prefs.edit().putBoolean("bar", true).apply();
            closeSheets();
            editor.setVisibility(View.VISIBLE);
            paint();
        }), ui.at(0, Ui.WRAP, 1, 8, 0));
        l.addView(r, ui.at(Ui.FILL, Ui.WRAP, 0, 0, 16));
        LinearLayout q = ui.stack(false);
        q.addView(ui.button("Keyboard", 15, () -> { closeSheets(); showKeys(true); }), ui.at(0, Ui.WRAP, 1, 0, 0));
        q.addView(ui.button("Leave", 15, this::leave), ui.at(0, Ui.WRAP, 1, 8, 0));
        l.addView(q, ui.at(Ui.FILL, Ui.WRAP, 0, 0, 8));
        stats = ui.text("", 13, Ui.SOFT);
        l.addView(stats, ui.at(Ui.FILL, Ui.WRAP, 0, 0, 12));
        paintStats();
        fill(panel, l);
    }

    private String editing = "";

    private void paintEditor() {
        if (!editing.equals(mac.get("app"))) { closeSheets(); return; }     // you switched to another app on the Mac
        String items = Json.str(mac.get("bar"), "");
        List<String> chosen = java.util.Arrays.asList(items.split(","));
        LinearLayout l = ui.stack(true);
        l.setPadding(ui.px(20), ui.px(20), ui.px(20), ui.px(20));
        TextView h = ui.text("Pen bar for " + Json.str(mac.get("appName"), "this app"), 20, Ui.TEXT);
        h.setTypeface(Typeface.DEFAULT_BOLD);
        l.addView(h);
        l.addView(ui.text("Tap to add or remove. Each Mac app keeps its own set. Tap Shift, Option, Cmd or Pan once to keep it on, or hold it down while you draw.", 15, Ui.SOFT), ui.at(Ui.FILL, Ui.WRAP, 0, 0, 4));
        LinearLayout row = null;
        int i = 0;
        for (Map.Entry<String, String[]> e : Bar.ACTIONS.entrySet()) {
            if (i % 6 == 0) { row = ui.stack(false); l.addView(row, ui.at(Ui.FILL, Ui.WRAP, 0, 0, i == 0 ? 16 : 8)); }
            TextView b = ui.button(e.getValue()[0], 14, () -> barItems(Bar.toggled(items, e.getKey())));
            b.setPadding(0, 0, 0, 0);
            if (chosen.contains(e.getKey())) ui.paint(b, Ui.GO, Ui.ON_GO);
            row.addView(b, ui.at(0, Ui.WRAP, 1, i++ % 6 == 0 ? 0 : 8, 0));
        }
        LinearLayout r = ui.stack(false);
        r.addView(ui.button("Reset", 15, () -> link.send(Json.of("t", "bar", "app", editing, "items", "default"))), ui.at(0, Ui.WRAP, 1, 0, 0));
        r.addView(ui.button("Done", 15, this::closeSheets), ui.at(0, Ui.WRAP, 1, 8, 0));
        l.addView(r, ui.at(Ui.FILL, Ui.WRAP, 0, 0, 20));
        fill(editor, l);
    }

    private void barItems(String items) {
        link.send(Json.of("t", "bar", "app", editing, "items", items));
        mac.put("bar", items);
        paint();
    }

    // ---------- keyboard ----------

    private Map<String, Object> withMods(Map<String, Object> m) { m.putAll(mods); return m; }
    private void clearMods() { if (mods.containsValue(true)) { for (String k : mods.keySet()) mods.put(k, false); paintKeys(); } }

    private void press(String key) {
        link.send(withMods(Json.of("t", "k", "code", key, "down", true)));
        link.send(withMods(Json.of("t", "k", "code", key, "down", false)));
        clearMods();
    }

    private void paintKeys() {
        keyRow.removeAllViews();
        String[] all = {"esc", "Escape", "tab", "Tab", "⌃", "ctrl", "⌥", "alt", "⌘", "meta", "⇧", "shift", "←", "ArrowLeft", "↑", "ArrowUp", "↓", "ArrowDown", "→", "ArrowRight"};
        for (int i = 0; i < all.length; i += 2) {
            String what = all[i + 1];
            boolean mod = mods.containsKey(what);
            TextView b = ui.button(all[i], 16, () -> { if (mod) { mods.put(what, !mods.get(what)); paintKeys(); } else press(what); });
            b.setMinHeight(ui.px(44));
            b.setFocusable(false);
            b.setContentDescription(what);
            if (mod && mods.get(what)) ui.paint(b, Ui.GO, Ui.ON_GO);
            keyRow.addView(b, ui.at(0, Ui.WRAP, 1, i == 0 ? 0 : 6, 0));
        }
        TextView done = ui.button("Done", 16, () -> showKeys(false));
        done.setFocusable(false);
        keyRow.addView(done, ui.at(0, Ui.WRAP, 1.4f, 6, 0));
    }

    private void showKeys(boolean on) {
        if ((keys.getVisibility() == View.VISIBLE) == on) return;
        keys.setVisibility(on ? View.VISIBLE : View.GONE);
        InputMethodManager m = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (on) {
            paintKeys();
            typing.requestFocus();
            typing.post(() -> m.showSoftInput(typing, 0));
        } else {
            for (String k : mods.keySet()) mods.put(k, false);
            hideKeyboard(typing);
            world.animate().translationY(0).setDuration(150);
        }
    }

    private void hideKeyboard(View from) {
        InputMethodManager m = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        m.hideSoftInputFromWindow(from.getWindowToken(), 0);
        from.clearFocus();
        fullScreen();
    }

    /** Keys of a real keyboard attached to the tablet. */
    private boolean hardKey(KeyEvent e) {
        String name = Keys.name(e.getKeyCode());
        if (name == null || (e.getAction() != KeyEvent.ACTION_DOWN && e.getAction() != KeyEvent.ACTION_UP)) return false;
        link.send(Json.of("t", "k", "code", name, "down", e.getAction() == KeyEvent.ACTION_DOWN, "rep", e.getRepeatCount() > 0,
            "ctrl", e.isCtrlPressed() || mods.get("ctrl"), "alt", e.isAltPressed() || mods.get("alt"), "meta", e.isMetaPressed() || mods.get("meta"), "shift", e.isShiftPressed() || mods.get("shift")));
        if (e.getAction() == KeyEvent.ACTION_UP) clearMods();
        return true;
    }

    @Override public boolean dispatchKeyEvent(KeyEvent e) {
        boolean live = coverBox().getVisibility() != View.VISIBLE;
        return live && hardKey(e) || super.dispatchKeyEvent(e);
    }

    @SuppressWarnings("deprecation")
    @Override public void onBackPressed() {
        if (coverBox().getVisibility() == View.VISIBLE) super.onBackPressed();
        else if (keys.getVisibility() == View.VISIBLE) showKeys(false);
        else if (editor.getVisibility() == View.VISIBLE) closeSheets();
        else togglePanel();             // a stray edge swipe should not throw you out of the picture
    }

    // ---------- every half second ----------

    private int ticks, seenShown, seenGot, tries, statShown, secondShown, fps;
    private long seenAt;

    private void tick() {
        main.postDelayed(this::tick, 500);
        ticks++;
        if (ticks % 4 == 0) link.send(Json.of("t", "ping", "at", SystemClock.uptimeMillis()));
        boolean live = state.equals("open") && cfgW > 0;
        long now = SystemClock.uptimeMillis();
        // If frames keep arriving but nothing new reaches the screen, playback is stuck: start it afresh.
        if (!live || video.shown != seenShown) {
            if (video.shown > seenShown + 10) tries = 0;
            seenShown = video.shown; seenGot = video.got; seenAt = now;
        } else if (video.got - seenGot > 3 && now - seenAt > 1500) {
            seenGot = video.got; seenAt = now;
            link.send(Json.of("t", "stuck", "player", "app", "tries", ++tries));
            if (tries > 2) { tries = 0; link.restart(); } else video.revive();
        }
        if (ticks % 2 == 0) { fps = video.shown - secondShown; secondShown = video.shown; paintStats(); }
        if (ticks % 20 == 0 && live) {
            link.send(Json.of("t", "stats", "player", "app", "fps", Math.round((video.shown - statShown) / 10f), "delay", Math.round(video.delay), "link", Math.round(rtt)));
            statShown = video.shown;
        }
    }

    private void paintStats() {
        if (stats != null) stats.setText(String.format(Locale.ROOT, "%d × %d, %d fps, %d ms link, %d ms to show", cfgW, cfgH, fps, Math.round(rtt), Math.max(0, Math.round(video.delay))));
    }
}
