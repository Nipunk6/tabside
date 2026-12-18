package app.tabside;

import android.annotation.SuppressLint;
import android.Manifest;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.media.AudioManager;
import android.net.Uri;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.text.InputType;
import android.util.Base64;
import android.util.DisplayMetrics;
import android.view.Choreographer;
import android.view.Display;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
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
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Tabside on the tablet: shows the Mac's picture and sends it touches, pen strokes and keys. */
public final class Main extends Activity implements Link.Listener, Gestures.Host, Files.Host, SurfaceHolder.Callback {
    private final Handler main = new Handler(Looper.getMainLooper());
    private SharedPreferences prefs;
    private Ui ui;
    private Link link;
    private Video video;
    private Gestures gestures;
    private Discover discover;
    private WifiManager.WifiLock wifi;
    private final Sound sound = new Sound();
    private Files files;
    private ClipboardManager clips;

    private FrameLayout root, world;
    private SurfaceView picture;
    private Stage stage;
    private View grip;
    private Bar bar, keysBar;
    private int[] room = new int[4];        // left, right, top, bottom: kept by the strips
    private String lastShape = "";
    private float leanX = 0.5f, leanY = 0.5f;      // which way the picture leans when it has room to spare
    private int sizeSent;

    /**
     * The strips keep their edges to themselves, and the picture fits in what is left. Left and right strips run the whole
     * height; top and bottom ones fit between them. Two on one edge sit side by side, the Mac keys nearer the edge.
     */
    private void dock() {
        int w = root.getWidth(), h = root.getHeight();
        if (w == 0 || h == 0 || !liveNow) return;
        int[] now = new int[4];
        Bar[] all = {keysBar, bar};
        for (Bar b : all) if (b.getVisibility() == View.VISIBLE && !b.across()) { int e = side(b.edge()); b.place(0, now[e], h, w, h); now[e] += b.band(h); }
        int from = now[0], length = w - now[0] - now[1];
        for (Bar b : all) if (b.getVisibility() == View.VISIBLE && b.across()) { int e = side(b.edge()); b.place(from, now[e], length, w, h); now[e] += b.band(length); }
        if (Arrays.equals(now, room)) return;
        room = now;
        leanX = now[0] > 0 && now[1] == 0 ? 0 : now[1] > 0 && now[0] == 0 ? 1 : 0.5f;
        leanY = now[2] > 0 && now[3] == 0 ? 0 : now[3] > 0 && now[2] == 0 ? 1 : 0.5f;
        FrameLayout.LayoutParams g = (FrameLayout.LayoutParams) grip.getLayoutParams();
        g.leftMargin = now[0];
        grip.setLayoutParams(g);
        layoutPicture();            // at once, rather than after the views have moved: no frame with the picture cut off
    }

    private static int side(String edge) { return edge.equals("left") ? 0 : edge.equals("right") ? 1 : edge.equals("top") ? 2 : 3; }

    /** While extending, the Mac's display takes the shape of the room the strips leave, so the picture fills it. */
    private int[] sizeNow() {
        int w = root.getWidth(), h = root.getHeight();
        if (!"extend".equals(mac.get("show")) || w == 0 || h == 0) return new int[] {screenW, screenH};
        float k = (float) screenW / Math.max(w, h);
        boolean wide = w >= h;
        int across = Math.round((wide ? w - room[0] - room[1] : h - room[2] - room[3]) * k / 8) * 8;
        int down = Math.round((wide ? h - room[2] - room[3] : w - room[0] - room[1]) * k / 8) * 8;
        return across > 300 && down > 300 ? new int[] {across, down} : new int[] {screenW, screenH};
    }

    private volatile int[] helloSize;

    private boolean liveNow;
    private long sizeAt;

    private final Runnable sizeLater = new Runnable() {
        @Override public void run() {
            if (!liveNow) return;           // asked again once the picture is back
            int[] s = sizeNow();
            helloSize = s;
            if (s[0] * 100000 + s[1] == sizeSent) return;
            // The Mac needs a few seconds to set up a display. Never ask more often than that.
            long wait = sizeAt + 4000 - SystemClock.uptimeMillis();
            if (wait > 0) { main.postDelayed(this, wait); return; }
            sizeAt = SystemClock.uptimeMillis();
            sizeSent = s[0] * 100000 + s[1];
            link.send(Json.of("t", "size", "w", s[0], "h", s[1]));
        }
    };

    private void sendSize() { main.removeCallbacks(sizeLater); main.postDelayed(sizeLater, 600); }
    private TypeBox typing;
    private LinearLayout cover, found, askBox;
    private TextView title, text, go, scanGo, note, stats;
    private EditText address, codeBox;
    private FrameLayout panel, editor, help;
    private HorizontalScrollView keys;
    private LinearLayout keyRow;

    private String state = "start";
    private volatile Map<String, Object> mac = new LinkedHashMap<>();
    private volatile int screenW, screenH;
    private int cfgW, cfgH, ime;
    private long worst;             // the longest wait for an answer since the last report
    private boolean slow;
    private final Map<String, Boolean> mods = new LinkedHashMap<>();
    private final Map<String, Object[]> macs = new LinkedHashMap<>();       // name -> host, port

    // ---------- life ----------

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = getSharedPreferences("tabside", MODE_PRIVATE);
        rememberCrashes();
        watch();
        ui = new Ui(this);
        for (String m : new String[] {"ctrl", "alt", "meta", "shift"}) mods.put(m, false);
        gestures = new Gestures(this);
        // On a phone everything is too small to hit with a finger, so it starts out as a trackpad.
        String finger = prefs.getString("finger", prefs.getBoolean("mouse", false) ? "mouse" : getResources().getConfiguration().smallestScreenWidthDp < 500 ? "pad" : "touch");
        gestures.mouseMode = finger.equals("mouse");
        gestures.pad = finger.equals("pad");
        gestures.penButton = prefs.getInt("penButton", Gestures.RIGHT_CLICK);
        link = new Link(this);
        video = new Video(new Video.Listener() {
            @Override public void ack(int id, long held) { link.send(Json.of("t", "ack", "id", id, "h", held)); }
            @Override public void needKey() { link.send(Json.of("t", "idr")); }
        });
        discover = new Discover(this, main, this::foundMac);
        files = new Files(this);
        clips = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        clips.addPrimaryClipChangedListener(clipWatch);
        setVolumeControlStream(AudioManager.STREAM_MUSIC);
        Catcher.front = this;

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
        useGuard();
        pairFrom(getIntent());
        if (b == null) sendShared(getIntent());
        tick();
    }

    /** Should the app fail, the reason goes to the Mac's log at the next connection. */
    // ---------- a watchdog ----------

    private static volatile long beat;
    private static Thread watcher;

    /**
     * If the screen's thread stops for 2 seconds, gives every touch back to the tablet, so its own "app isn't responding"
     * message can be answered, and keeps where the thread was stuck for the Mac's log. Takes them again once it moves.
     */
    private void watch() {
        Runnable tick = new Runnable() {
            @Override public void run() { beat = SystemClock.uptimeMillis(); main.postDelayed(this, 400); }
        };
        main.post(tick);
        if (watcher != null) return;
        SharedPreferences p = prefs;
        watcher = new Thread(() -> {
            boolean let = false;
            while (true) {
                try { Thread.sleep(500); } catch (InterruptedException e) { return; }
                long late = SystemClock.uptimeMillis() - beat;
                Catcher c = Catcher.it;
                if (late > 2000 && !let && c != null && c.taking()) {
                    let = true;
                    Catcher.letGo();
                    StringBuilder b = new StringBuilder("for " + late + " ms at");
                    for (StackTraceElement s : Looper.getMainLooper().getThread().getStackTrace()) { b.append(" | ").append(s); if (b.length() > 1400) break; }
                    p.edit().putString("froze", b.toString()).commit();
                } else if (late < 1000 && let) {
                    let = false;
                    Main f = Catcher.front;
                    if (f != null) f.main.post(f::catchTouches);        // moving again: take them back
                }
            }
        }, "watchdog");
        watcher.setDaemon(true);
        watcher.start();
    }

    private void rememberCrashes() {
        Thread.UncaughtExceptionHandler usual = Thread.getDefaultUncaughtExceptionHandler();
        SharedPreferences p = prefs;
        Thread.setDefaultUncaughtExceptionHandler((t, e) -> {
            // First of all, give the touch screen back: Android keeps a crashed app alive while it shows its message,
            // and the message cannot be tapped while the takeover still holds every touch.
            Catcher.letGo();
            String why = android.util.Log.getStackTraceString(e);
            p.edit().putString("crash", why.substring(0, Math.min(1500, why.length())).replaceAll("\\s*\n\\s*", " | ")).commit();
            if (usual != null) usual.uncaughtException(t, e);
        });
    }

    @Override protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        if (pairFrom(i)) connect();
        sendShared(i);
    }

    /** tabside://pair?h=address&p=port&k=code, from the QR page or over the cable. */
    private boolean pairFrom(Intent i) {
        Uri u = i == null ? null : i.getData();
        if (u == null || !"tabside".equals(u.getScheme()) || u.isOpaque()) return false;
        return pair(u.getQueryParameter("h"), u.getQueryParameter("p"), u.getQueryParameter("k"));
    }

    /** What the QR code in the Mac's window says: https://address:port/#k=code */
    private boolean pairScanned(String s) {
        Uri u = Uri.parse(s.trim());
        String k = u.getFragment();
        if (u.isOpaque() || !("https".equals(u.getScheme()) || "http".equals(u.getScheme())) || k == null || !k.startsWith("k=") || Link.cleanCode(k.substring(2)).length() != 12) return false;
        return pair(u.getHost(), String.valueOf(u.getPort()), k.substring(2));
    }

    private boolean pair(String h, String p, String k) {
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
        closeScan();
        gestures.drop();
        bar.release();
        keysBar.release();
        link.stop();
        files.linked(false);
        sound.stop();
        discover.stop();
        if (wifi != null) wifi.release();
        state = "connecting";
        cfgW = 0;
        pinned = false;         // once out of sight we are not pinned any more, however that came about
    }

    @Override protected void onDestroy() { super.onDestroy(); main.removeCallbacksAndMessages(null); video.close(); files.close(); sound.stop(); clips.removePrimaryClipChangedListener(clipWatch); if (Catcher.front == this) { Catcher.front = null; if (Catcher.it != null) Catcher.it.hold(false, false, false); } }

    @Override public void onWindowFocusChanged(boolean has) { super.onWindowFocusChanged(has); focused = has; if (has) { fullScreen(); applyGuard(); shareClip(); } catchTouches(); }

    @Override protected void onPause() { super.onPause(); focused = false; catchTouches(); }

    @SuppressWarnings("deprecation")
    private void fullScreen() {
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            WindowInsetsController c = getWindow().getInsetsController();
            if (c != null) {
                c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                c.hide(WindowInsets.Type.statusBars());
                // With its bar in place, the tablet's home and back swipes work at the first try.
                if (guard()) c.hide(WindowInsets.Type.navigationBars()); else c.show(WindowInsets.Type.navigationBars());
            }
        } else getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
            | View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
    }

    @Override public void surfaceCreated(SurfaceHolder h) { video.setSurface(h.getSurface()); }
    @Override public void surfaceChanged(SurfaceHolder h, int f, int w, int hh) { }
    @Override public void surfaceDestroyed(SurfaceHolder h) { video.setSurface(null); }

    // ---------- the link (background threads) ----------

    @Override public Map<String, Object> hello() {
                int[] s = helloSize != null ? helloSize : new int[] {screenW, screenH};      // read on the main thread
                sizeSent = s[0] * 100000 + s[1];
                return Json.of("w", s[0], "h", s[1], "player", "app");
            }
    @Override public void onFrame(int id, boolean key, byte[] b, int off, int len) { video.frame(id, key, b, off, len); }

    @Override public void onState(String s) {
        main.post(() -> {
            if (s.equals("connecting") && state.equals("offline")) return;      // keep saying so instead of flickering
            state = s;
            if (!s.equals("open")) { cfgW = 0; gestures.drop(); }
            else {
                learnName();
                introduce();
                if (link.gaveUp) { link.gaveUp = false; tell("reconnected after the connection got stuck, " + radio()); }
                discover.start();       // only to learn the Mac's name, so it can be found again at another address
                main.postDelayed(() -> { if (state.equals("open")) discover.stop(); }, 10000);     // searching costs the Wi-Fi time
            }
            files.linked(s.equals("open"));
            if (!s.equals("open")) sound.stop();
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
        else if (t.equals("state")) main.post(() -> { mac = m; hear(Boolean.TRUE.equals(m.get("sound"))); paint(); shareClip(); });
        else if (t.equals("file")) files.message(m);
        else if (t.equals("clip")) { String text = Json.str(m.get("text"), ""); main.post(() -> clipArrived(text)); }
    }

    private volatile boolean soundHere;

    private void hear(boolean on) { soundHere = on; if (!on) sound.stop(); }

    @Override public void onSound(byte[] b, int off, int len) { if (soundHere) sound.play(b, off, len); }
    @Override public void onPiece(int id, byte[] b, int off, int len) { files.piece(id, b, off, len); }

    // ---------- gestures ----------

    @Override public void send(Map<String, Object> m) {
        if ("w".equals(m.get("t"))) tellOnce("swipe " + m.get("d") + (lastCaught != null ? ", caught" : ", not caught"));
        if (cfgW > 0 || "file".equals(m.get("t"))) link.send(m);
    }

    @Override public Object later(Runnable r, long ms) { main.postDelayed(r, ms); return r; }
    @Override public void cancel(Object token) { if (token != null) main.removeCallbacks((Runnable) token); }
    @Override public void frame(Gestures.Frame r) { Choreographer.getInstance().postFrameCallback(ns -> r.at(ns / 1e6)); }
    @Override public void spot(float x, float y, int s) { stage.spot(x, y, s); }
    @Override public void pen(float x, float y, int s) { stage.pen(x, y, s); }
    @Override public void stolen(int fingers) {
        tellOnce("the tablet took " + fingers + " fingers away");
        if (++stolen > 1 && !prefs.getBoolean("toldStolen", false)) { tellStolen = true; paint(); }
    }

    @Override public void penMode(int what, boolean on) {
        String name = what == Gestures.ERASE ? "Eraser" : "Pan";
        say(on ? name + " on. Press the pen button again to switch it off." : name + " off.");
    }

    // ---------- keeping the tablet's own gestures out ----------

    private boolean focused;

    private MotionEvent lastCaught;         // the newest touch that came through the service and has not ended

    /** With the accessibility service on, every touch comes to us first and the tablet's gestures never start. */
    private void catchTouches() {
        if (Catcher.it == null || Catcher.front != this) return;
        boolean live = focused && state.equals("open") && cfgW > 0, all = live && guard() && ime == 0;      // the on-screen keyboard needs the tablet to work as usual
        // With the tablet's own gestures allowed, nothing is caught at all, not even the pen button. On this Lenovo, any
        // catching left on (the pen, or only its button) kept every finger from reaching the app: Android keeps its
        // accessibility filter in the way while anything is caught. Without it, touches take the tablet's usual road.
        boolean any = live && guard();
        try { if (Catcher.it.hold(all, false, any) && !all) endCaught(); } catch (RuntimeException e) { tell("catching failed: " + e); }
    }

    void catcherChanged(boolean on) {
        main.post(() -> {
            if (!on) endCaught(); else if (state.equals("open")) say("Every gesture now goes to your Mac.");
            tell(on ? "gesture service started" : "gesture service stopped");
            paint();
        });
    }

    /** Whatever was going on ends here: the rest of it will not come our way. */
    private void endCaught() {
        if (lastCaught == null) return;
        MotionEvent e = lastCaught;
        lastCaught = null;
        e.setAction(MotionEvent.ACTION_CANCEL);
        dispatchTouchEvent(e);
        e.recycle();
    }

    void caught(MotionEvent e) {
        int a = e.getActionMasked();
        InputDevice d = e.getDevice();
        if (a == MotionEvent.ACTION_DOWN || a == MotionEvent.ACTION_HOVER_ENTER)
            tellOnce("caught " + (a == MotionEvent.ACTION_DOWN ? "touch" : "hover") + ": tool " + e.getToolType(0) + ", source " + Integer.toHexString(e.getSource()) + ", from " + (d == null ? "?" : d.getName()));
        if (e.getPointerCount() > 2 && a == MotionEvent.ACTION_POINTER_DOWN) tellOnce("caught " + e.getPointerCount() + " fingers");
        int[] at = new int[2];
        getWindow().getDecorView().getLocationOnScreen(at);
        e.offsetLocation(-at[0], -at[1]);
        switch (a) {
            case MotionEvent.ACTION_HOVER_ENTER: case MotionEvent.ACTION_HOVER_MOVE: case MotionEvent.ACTION_HOVER_EXIT:
            case MotionEvent.ACTION_SCROLL: case MotionEvent.ACTION_BUTTON_PRESS: case MotionEvent.ACTION_BUTTON_RELEASE:
                dispatchGenericMotionEvent(e); return;
            default:
        }
        if (lastCaught != null) lastCaught.recycle();
        lastCaught = a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL ? null : MotionEvent.obtain(e);
        if (a == MotionEvent.ACTION_DOWN && e.getToolType(0) == MotionEvent.TOOL_TYPE_FINGER) caughtDowns++;
        inCaught = true;
        try { dispatchTouchEvent(e); } finally { inCaught = false; }
    }

    // For the Mac's log.
    private final HashSet<String> told = new HashSet<>();
    private void tell(String what) { link.send(Json.of("t", "note", "text", what)); }
    private void tellOnce(String what) { if (told.size() < 40 && told.add(what)) tell(what); }

    /** Switched on in the tablet's settings, whether or not Android has it running yet. */
    private boolean catcherAllowed() {
        try { String all = Settings.Secure.getString(getContentResolver(), "enabled_accessibility_services"); return all != null && all.contains(getPackageName() + "/"); }
        catch (RuntimeException e) { return Catcher.it != null; }
    }

    /** Is the part that can take over gestures in this version of the app? */
    private boolean hasCatcher() {
        if (Build.VERSION.SDK_INT < Catcher.NEEDS) return false;
        try { getPackageManager().getServiceInfo(new ComponentName(this, Catcher.class), 0); return true; } catch (PackageManager.NameNotFoundException e) { return false; }
    }

    private int stolen;
    private boolean asked;
    private boolean tellStolen, pinned;

    /** Who gets three fingers and the edges: the Mac, or the tablet as usual. */
    private void useGuard() {
        gestures.many = guard();
        stage.keepEdges(guard());
        fullScreen();
    }

    private boolean guard() { return prefs.getBoolean("guard", true); }

    /**
     * Pinning is Android's way of holding a screen in place: no switching apps, no home, no notifications. A secure
     * window cannot be captured, so a screenshot gesture has nothing to take.
     */
    private void applyGuard() {
        // Once pinned, stay so through short connection drops: Android asks for confirmation every time.
        if (!pinned && help.getVisibility() == View.VISIBLE) return;         // one question at a time
        boolean want = guard() && !Catcher.canTouch() && (pinned || (state.equals("open") && cfgW > 0));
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

    private void open(Intent i) {
        closeSheets();
        if (pinned) try { stopLockTask(); } catch (RuntimeException ignored) { }
        pinned = false;
        try { startActivity(i); } catch (RuntimeException e) { say("Open the tablet’s Settings app yourself; this tablet does not allow a shortcut to it."); }
    }

    // ---------- the pen's button ----------

    private final HashSet<Integer> toldKeys = new HashSet<>();
    private boolean testing;
    private String heard;

    /**
     * The button of a Bluetooth pen does not come with the pen's strokes but as a key press of its own, with a number
     * the maker chose: Lenovo's use 600 to 604 or 240.
     */
    boolean penKey(KeyEvent e) {
        int k = e.getKeyCode();
        InputDevice d = e.getDevice();
        String from = d == null ? "" : d.getName();
        boolean pen = from.matches("(?i).*(\\bpen\\b|stylus|pencil).*") || (k >= 308 && k <= 311) || (k >= 600 && k <= 609) || k == 240 || k == prefs.getInt("penKey", -1);
        if (!pen) {
            boolean usual = Keys.name(k) != null || e.isSystem() || KeyEvent.isModifierKey(k);
            if (!testing || usual) return false;
            prefs.edit().putInt("penKey", k).apply();
        }
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
        if (toldKeys.add(k)) link.send(Json.of("t", "note", "text", "pen button: key " + k + ", scan code " + e.getScanCode() + ", from " + from));
        if (testing) { if (down) { heard = "key " + k + (from.isEmpty() ? "" : ", from " + from); paintHelp(); } return true; }
        if (e.getRepeatCount() == 0) gestures.pressButton(down);
        return true;
    }

    /** Other pens report the button along with their position. */
    private void listen(MotionEvent e) {
        if (!testing || heard != null || (e.getButtonState() & (MotionEvent.BUTTON_STYLUS_PRIMARY | MotionEvent.BUTTON_STYLUS_SECONDARY | MotionEvent.BUTTON_SECONDARY)) == 0) return;
        heard = "it together with the pen’s position";
        paintHelp();
    }

    @Override public boolean dispatchTouchEvent(MotionEvent e) {
        listen(e);
        if (!inCaught && e.getActionMasked() == MotionEvent.ACTION_DOWN) {
            windowDowns++;
            int f = e.getFlags();       // 1 and 2: another app's window lies over this one
            tellOnce("touch the usual way: tool " + e.getToolType(0) + ", from " + (e.getDevice() == null ? "?" : e.getDevice().getName()) + ((f & 3) != 0 ? ", covered by another window" : ""));
        }
        return super.dispatchTouchEvent(e);
    }

    private boolean inCaught;
    private int windowDowns, caughtDowns;

    /** For the Mac's log: where finger touches came from in the last few seconds, and how many were taken for a palm. */
    private void reportTouches() {
        if (windowDowns + caughtDowns + gestures.palms == 0) return;
        tell(String.format(Locale.ROOT, "own gestures %s: %d touches the usual way, %d through the takeover, %d taken for a palm%s",
            guard() ? "blocked" : "allowed", windowDowns, caughtDowns, gestures.palms, gestures.palms > 0 ? " (" + gestures.palmWhy + ")" : ""));
        windowDowns = caughtDowns = gestures.palms = 0;
    }
    @Override public boolean dispatchGenericMotionEvent(MotionEvent e) { listen(e); return super.dispatchGenericMotionEvent(e); }

    /** For the Mac's log, so that a pen or tablet that behaves differently can be understood from there. */
    private void introduce() {
        StringBuilder b = new StringBuilder(Build.MODEL + ", Android " + Build.VERSION.RELEASE + ", gestures " + (Catcher.canTouch() ? "taken over" : !hasCatcher() ? "not in this version" : catcherAllowed() ? "allowed but not running" : "not switched on") + ", app " + version() + ", inputs:");
        for (int id : InputDevice.getDeviceIds()) { InputDevice d = InputDevice.getDevice(id); if (d != null) b.append(" [").append(d.getName()).append(']'); }
        tell(b.toString());
        String crash = prefs.getString("crash", null);
        if (crash != null) { tell("the app had failed: " + crash); prefs.edit().remove("crash").apply(); }
        String froze = prefs.getString("froze", null);
        if (froze != null) { tell("the app had frozen: " + froze); prefs.edit().remove("froze").apply(); }
    }

    private String version() {
        try { return getPackageManager().getPackageInfo(getPackageName(), 0).versionName; } catch (PackageManager.NameNotFoundException e) { return "?"; }
    }

    // ---------- clipboard ----------

    private final ClipboardManager.OnPrimaryClipChangedListener clipWatch = this::shareClip;
    private long clipSeen;
    private String clipFromMac;

    private boolean clipShared() { return Boolean.TRUE.equals(mac.get("clip")); }

    /** Android lets an app read the clipboard only while it is in front, so this also runs on coming back. */
    private void shareClip() {
        if (!focused) return;
        ClipDescription d = clips.getPrimaryClipDescription();
        if (d == null) return;
        long at = d.getTimestamp();
        if (clipSeen == 0) { clipSeen = Math.max(1, at); return; }          // what was there before we started stays private
        if (at <= clipSeen || !state.equals("open") || mac.isEmpty()) return;
        clipSeen = at;
        if (!clipShared() || !d.hasMimeType("text/*") || (d.getExtras() != null && d.getExtras().getBoolean("android.content.extra.IS_SENSITIVE"))) return;
        ClipData c = clips.getPrimaryClip();
        if (c == null || c.getItemCount() == 0) return;
        CharSequence text = c.getItemAt(0).coerceToText(this);
        if (text == null || text.length() == 0 || text.toString().equals(clipFromMac)) return;
        Map<String, Object> m = Json.of("t", "clip", "text", text.toString());
        if (text.length() > 50000 || Link.plain(m).length > 59000) { say("That is too long to share with your Mac’s clipboard."); return; }
        clipFromMac = null;
        link.send(m);
    }

    private void clipArrived(String text) {
        if (!clipShared() || text.isEmpty()) return;
        clipFromMac = text;
        try { clips.setPrimaryClip(ClipData.newPlainText("From Mac", text)); } catch (RuntimeException e) { android.util.Log.w("Tabside", "clipboard", e); }
    }

    // ---------- files ----------

    private static final int PICK = 7;

    private void pickFiles() {
        closeSheets();
        if (pinned) try { stopLockTask(); } catch (RuntimeException ignored) { }
        pinned = false;
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*").putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        try { startActivityForResult(i, PICK); } catch (RuntimeException e) { say("This tablet has no file picker. Use Share in another app and choose Tabside."); }
    }

    @Override protected void onActivityResult(int request, int result, Intent i) {
        super.onActivityResult(request, result, i);
        if (request != PICK || result != RESULT_OK || i == null) return;
        ClipData c = i.getClipData();
        if (c != null) for (int n = 0; n < c.getItemCount(); n++) addFile(c.getItemAt(n).getUri());
        else addFile(i.getData());
    }

    /** "Share" in another app. */
    @SuppressWarnings("deprecation")
    private void sendShared(Intent i) {
        if (i == null || (i.getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) return;       // already sent back then
        if (Intent.ACTION_SEND.equals(i.getAction())) {
            Object u = i.getParcelableExtra(Intent.EXTRA_STREAM);
            if (u instanceof Uri) addFile((Uri) u); else say("Only files can be sent this way. For text, copy it instead.");
        } else if (Intent.ACTION_SEND_MULTIPLE.equals(i.getAction())) {
            List<?> all = i.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
            if (all != null) for (Object u : all) if (u instanceof Uri) addFile((Uri) u);
        }
    }

    private void addFile(Uri u) {
        // Only what another app hands over, never a path into our own private folder.
        if (u != null && "content".equals(u.getScheme())) files.add(new Picked(u));
    }

    private final class Picked implements Files.Source {
        private final Uri uri;
        private File copy;

        Picked(Uri u) { uri = u; }

        @Override public String name() {
            try (Cursor c = getContentResolver().query(uri, new String[] {OpenableColumns.DISPLAY_NAME}, null, null, null)) {
                if (c != null && c.moveToFirst() && c.getString(0) != null) return c.getString(0);
            }
            return "From tablet";
        }

        @Override public long size() throws IOException {
            if (copy != null) return copy.length();
            try (ParcelFileDescriptor f = getContentResolver().openFileDescriptor(uri, "r")) { if (f != null && f.getStatSize() >= 0) return f.getStatSize(); }
            // Some files, such as ones kept online, only show their length once read to the end.
            File t = File.createTempFile("send", null, getCacheDir());
            t.deleteOnExit();
            try (InputStream in = getContentResolver().openInputStream(uri); OutputStream out = new FileOutputStream(t)) {
                if (in == null) throw new IOException("nothing there");
                byte[] b = new byte[1 << 16];
                for (int n; (n = in.read(b)) > 0; ) out.write(b, 0, n);
            }
            copy = t;
            return t.length();
        }

        @Override public InputStream open() throws IOException { return copy != null ? new FileInputStream(copy) : getContentResolver().openInputStream(uri); }
    }

    @Override public void piece(int id, byte[] b, int len) { link.piece(id, b, len); }

    @Override public Files.Target target(String name) throws IOException {
        ContentValues v = new ContentValues();
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
        v.put(MediaStore.MediaColumns.IS_PENDING, 1);
        Uri u = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
        if (u == null) throw new IOException("no place to save");
        return new Files.Target() {
            @Override public OutputStream open() throws IOException { return getContentResolver().openOutputStream(u); }
            @Override public void keep() throws IOException {
                ContentValues done = new ContentValues();
                done.put(MediaStore.MediaColumns.IS_PENDING, 0);
                if (getContentResolver().update(u, done, null, null) < 1) throw new IOException("not saved");
            }
            @Override public void discard() { getContentResolver().delete(u, null, null); }
        };
    }

    // ---------- a word to the person ----------

    private String said;
    private final Runnable hush = () -> { said = null; paintNote(); };

    @Override public void say(String text) {
        main.post(() -> {
            said = text;
            main.removeCallbacks(hush);
            main.postDelayed(hush, 4000);
            paintNote();
        });
    }

    private void paintNote() {
        boolean live = state.equals("open") && cfgW > 0, off = live && Boolean.FALSE.equals(mac.get("input"));
        boolean held = live && slow;
        note.setText(said != null ? said : held ? "The connection is stuck. Reconnecting if your Mac stays silent…" : off ? "Touch is off: allow Tabside under Accessibility on your Mac."
            : "The tablet keeps some three-finger swipes for itself. Tap here to send them to your Mac.");
        note.setVisibility(said != null || held || off || (live && tellStolen) ? View.VISIBLE : View.GONE);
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
        // A swipe that starts on the handle does what three fingers do, on tablets that keep those for themselves.
        handle.setOnTouchListener(new View.OnTouchListener() {
            float x, y;
            boolean done;

            @Override public boolean onTouch(View v, MotionEvent e) {
                float dx = e.getRawX() - x, dy = e.getRawY() - y;
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN: x = e.getRawX(); y = e.getRawY(); done = false; break;
                    case MotionEvent.ACTION_MOVE:
                        if (done || Math.max(Math.abs(dx), Math.abs(dy)) < ui.px(36)) break;
                        done = true;
                        send(Json.of("t", "w", "d", Math.abs(dx) > Math.abs(dy) ? (dx < 0 ? "left" : "right") : dy < 0 ? "up" : "down"));
                        break;
                    case MotionEvent.ACTION_UP: if (!done) v.performClick(); break;
                    default:
                }
                return true;
            }
        });
        grip = handle;
        root.addView(grip, at(ui.px(36), ui.px(96), Gravity.CENTER_VERTICAL | Gravity.LEFT));

        bar = new Bar(this, ui, m -> link.send(m), prefs, "bar", "pen", "pen bar", "right", true, this::dock, this::sendSize, () -> openEditor(false));
        bar.setVisibility(View.GONE);
        root.addView(bar, at(Ui.WRAP, Ui.WRAP, Gravity.TOP | Gravity.LEFT));
        // The Mac's top row and the gestures one hand cannot make. Across the top by default.
        keysBar = new Bar(this, ui, m -> link.send(m), prefs, "keys", "keys", "Mac keys", "top", false, this::dock, this::sendSize, () -> openEditor(true));
        keysBar.setVisibility(View.GONE);
        root.addView(keysBar, at(Ui.WRAP, Ui.WRAP, Gravity.TOP | Gravity.LEFT));
        root.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> { if (r - l != or - ol || b - t != ob - ot) main.post(this::dock); });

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
        note.setOnClickListener(v -> { if (said != null || !tellStolen) return; tellStolen = false; prefs.edit().putBoolean("toldStolen", true).apply(); openHelp(false); paint(); });
        root.addView(note, np);

        panel = sheet(368, Gravity.CENTER_VERTICAL | Gravity.LEFT, 0);
        editor = sheet(620, Gravity.CENTER, 0xB80A0C10);
        help = sheet(560, Gravity.CENTER, 0xB80A0C10);
        buildCover();
        setContentView(root);

        root.setOnApplyWindowInsetsListener((v, insets) -> {
            @SuppressWarnings("deprecation") int below = Build.VERSION.SDK_INT >= 30 ? insets.getInsets(WindowInsets.Type.ime()).bottom : insets.getSystemWindowInsetBottom();
            ime = below;
            catchTouches();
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
        askBox.addView(found, ui.at(Ui.FILL, Ui.WRAP, 0, 0, 4));
        askBox.addView(address, ui.at(Ui.FILL, Ui.WRAP, 0, 0, 12));
        askBox.addView(codeBox, ui.at(Ui.FILL, Ui.WRAP, 0, 0, 12));
        go = ui.strong("", this::coverPressed);
        cover.addView(title);
        cover.addView(text, ui.at(Ui.FILL, Ui.WRAP, 0, 0, 8));
        scanGo = ui.strong("Scan the QR code", this::scan);
        cover.addView(scanGo, ui.at(Ui.FILL, Ui.WRAP, 0, 0, 20));
        cover.addView(askBox, ui.at(Ui.FILL, Ui.WRAP, 0, 0, 24));
        askBox.addView(ui.text("Or fill it in", 14, Ui.SOFT), 0);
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

    // ---------- the QR code ----------

    private static final int CAMERA = 8;
    private Scan scan;

    private void scan() {
        hideKeyboard(codeBox);
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) { requestPermissions(new String[] {Manifest.permission.CAMERA}, CAMERA); return; }
        if (scan != null) return;
        scan = new Scan(this, ui, new Scan.Done() {
            @Override public boolean code(String text) {
                if (!pairScanned(text)) return false;
                closeScan();
                link.stop();
                state = "connecting";
                connect();
                return true;
            }
            @Override public void failed() { closeScan(); text.setText("The camera could not be used. Fill in the address and code instead."); }
            @Override public void closed() { closeScan(); }
        });
        root.addView(scan, at(Ui.FILL, Ui.FILL, Gravity.CENTER));
    }

    private void closeScan() {
        if (scan == null) return;
        scan.close();
        root.removeView(scan);
        scan = null;
    }

    @Override public void onRequestPermissionsResult(int request, String[] names, int[] given) {
        super.onRequestPermissionsResult(request, names, given);
        if (request != CAMERA || given.length == 0) return;
        if (given[0] == PackageManager.PERMISSION_GRANTED) scan();
        else text.setText("Without the camera, fill in the address and code by hand. You can allow the camera later under App info, Permissions.");
    }

    // ---------- painting ----------

    /** The room for the picture: the screen less what the strips keep. Known before the views have moved. */
    private int roomW() { return (root.getWidth() > 0 ? root.getWidth() : stage.getWidth()) - room[0] - room[1]; }
    private int roomH() { return (root.getHeight() > 0 ? root.getHeight() : stage.getHeight()) - room[2] - room[3]; }

    private void layoutPicture() {
        int w = roomW(), h = roomH();
        if (w == 0 || h == 0 || cfgW == 0) return;
        float k = Math.min((float) w / cfgW, (float) h / cfgH);
        // Within a pixel or two of the full screen, fill it: the edges were only lost to rounding.
        int pw = Math.round(cfgW * k), ph = Math.round(cfgH * k);
        if (w - pw < 4) pw = w;
        if (h - ph < 4) ph = h;
        // Placed exactly, from the screen's corner: the room the strips leave, leaning against a strip if there is room to spare.
        int x = room[0] + Math.round((w - pw) * leanX), y = room[2] + Math.round((h - ph) * leanY);
        FrameLayout.LayoutParams p = (FrameLayout.LayoutParams) picture.getLayoutParams();
        if (p.width != pw || p.height != ph || p.leftMargin != x || p.topMargin != y || p.gravity != (Gravity.TOP | Gravity.LEFT)) {
            p.width = pw;
            p.height = ph;
            p.leftMargin = x;
            p.topMargin = y;
            p.rightMargin = p.bottomMargin = 0;
            p.gravity = Gravity.TOP | Gravity.LEFT;
            picture.setLayoutParams(p);
        }
        picX = x;
        picY = y;
        showW = pw;
        showH = ph;
        look();
    }

    private void paint() {
        String problem = Json.str(mac.get("problem"), null);
        boolean open = state.equals("open"), live = open && cfgW > 0 && problem == null, ask = state.equals("start") || state.equals("badcode");
        String a, b, c = null;
        switch (state) {
            case "start": a = "Connect to your Mac"; b = "Open Tabside on your Mac. Its window shows a QR code, and the address and code below it."; c = "Connect"; break;
            case "badcode": a = "That code didn’t work"; b = "Scan the QR code in the Tabside window on your Mac again, or check the code you typed."; c = "Connect"; break;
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
        ui.paint(go, ask ? Ui.BUTTON : Ui.GO, ask ? Ui.TEXT : Ui.ON_GO);
        boolean canScan = ask || state.equals("offline");
        scanGo.setVisibility(canScan ? View.VISIBLE : View.GONE);
        ui.paint(scanGo, ask ? Ui.GO : Ui.BUTTON, ask ? Ui.ON_GO : Ui.TEXT);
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
        boolean keysOn = live && prefs.getBoolean("keys", false);
        if (!keysOn) keysBar.release();
        keysBar.setVisibility(keysOn ? View.VISIBLE : View.GONE);
        if (keysOn) keysBar.show(prefs.getString("keysItems", Bar.MAC_KEYS));
        // While the Mac sets up a display of a new shape, the picture is gone for a moment and the strips with it. The room
        // they keep must not change then: asking for a display without them, then with them again, would never end.
        liveNow = live;
        if (live) dock();
        // Switching to extend, or showing or removing a strip, may change the shape of the room for the picture. Only what
        // you chose counts here, not whether the strips happen to be on screen this moment. A pen bar that changes with the
        // Mac app does not either: the Mac would have to set up its display again each time.
        String shape = mac.get("show") + "," + prefs.getBoolean("bar", false) + "," + prefs.getBoolean("keys", false);
        if (live && !shape.equals(lastShape)) { lastShape = shape; sendSize(); }
        if (panel.getVisibility() == View.VISIBLE) paintPanel();
        if (editor.getVisibility() == View.VISIBLE) paintEditor();
        if (help.getVisibility() == View.VISIBLE) paintHelp();
        paintNote();
        // Once each time the app starts: without this switch the tablet keeps three-finger swipes for itself.
        if (live && !asked && guard() && hasCatcher() && !Catcher.canTouch() && !catcherAllowed()) { asked = true; openHelp(false); }
        catchTouches();
        applyGuard();
    }

    private void closeSheets() { panel.setVisibility(View.GONE); editor.setVisibility(View.GONE); help.setVisibility(View.GONE); testing = false; stats = null; }

    private void togglePanel() {
        boolean show = panel.getVisibility() != View.VISIBLE;
        closeSheets();
        if (show) { panel.setVisibility(View.VISIBLE); paintPanel(); }
    }

    private void heading(LinearLayout to, String s) { to.addView(ui.text(s, 14, Ui.SOFT), ui.at(Ui.WRAP, Ui.WRAP, 0, 0, to.getChildCount() == 0 ? 0 : 12)); }

    /** Shows the choice at once; the Mac confirms it with a fresh state a moment later. */
    private void choose(String t, String key, Object value) {
        link.send(Json.of("t", t, "v", value));
        mac.put(key, value instanceof Integer ? (Object) Double.valueOf((Integer) value) : value);
        paintPanel();
    }

    private void choice(LinearLayout to, String title, String now, Ui.Pick pick, String... pairs) {
        heading(to, title);
        to.addView(ui.choices(now, pick, pairs), ui.at(Ui.FILL, Ui.WRAP, 0, 0, 6));
    }

    private void pair(LinearLayout to, View left, View right) {
        LinearLayout r = ui.stack(false);
        r.addView(left, ui.at(0, Ui.WRAP, 1, 0, 0));
        r.addView(right, ui.at(0, Ui.WRAP, 1, 8, 0));
        to.addView(r, ui.at(Ui.FILL, Ui.WRAP, 0, 0, 8));
    }

    /** Everything in one list, so that each option is one tap away. */
    private void paintPanel() {
        LinearLayout l = ui.stack(true);
        l.setPadding(ui.px(16), ui.px(14), ui.px(16), ui.px(14));
        String show = Json.str(mac.get("show"), null);
        if (show != null) choice(l, "This screen shows", show, v -> choose("show", "show", v), "Same as the Mac", "mirror", "Extra space", "extend");
        if ("extend".equals(show) && mac.get("sizes") instanceof List && !((List<?>) mac.get("sizes")).isEmpty()) {
            heading(l, "Resolution, from larger text to more space");
            int now = (int) Json.num(mac.get("size"), 0), i = 0;
            LinearLayout row = null;
            for (Object o : (List<?>) mac.get("sizes")) {
                if (!(o instanceof Map)) continue;
                int w = (int) Json.num(((Map<?, ?>) o).get("w"), 0), h = (int) Json.num(((Map<?, ?>) o).get("h"), 0);
                if (i++ % 3 == 0) { row = ui.stack(false); l.addView(row, ui.at(Ui.FILL, Ui.WRAP, 0, 0, 6)); }
                TextView b = small(w + " × " + h, () -> choose("res", "size", w));
                if (w == now) ui.paint(b, Ui.GO, Ui.ON_GO);
                row.addView(b, ui.at(0, Ui.WRAP, 1, i % 3 == 1 ? 0 : 6, 0));
            }
        }
        choice(l, "Quality", String.valueOf((int) Json.num(mac.get("quality"), 1)), v -> choose("quality", "quality", Integer.valueOf(v)), "Sharp", "0", "Balanced", "1", "Fast", "2");
        choice(l, "One finger works like", gestures.pad ? "pad" : gestures.mouseMode ? "mouse" : "touch", v -> {
            gestures.drop();
            gestures.pad = v.equals("pad");
            gestures.mouseMode = v.equals("mouse");
            prefs.edit().putString("finger", v).apply();
            look();
            paintPanel();
        }, "Touch", "touch", "Mouse", "mouse", "Trackpad", "pad");
        if (gestures.pad) choice(l, "Magnify", zoomName(), v -> { prefs.edit().putString("zoom", v).apply(); look(); paintPanel(); }, "1×", "1", "1.5×", "1.5", "2×", "2", "3×", "3");
        choice(l, "Pen button", String.valueOf(gestures.penButton), v -> {
            gestures.setPenButton(Integer.parseInt(v));
            prefs.edit().putInt("penButton", gestures.penButton).apply();
            paintPanel();
        }, "Right click", "0", "Eraser", "1", "Pan", "2");
        choice(l, "This device’s own gestures", guard() ? "off" : "on", v -> {
            prefs.edit().putBoolean("guard", v.equals("off")).apply();
            tell("own gestures " + (guard() ? "blocked" : "allowed") + ", gesture service " + (Catcher.canTouch() ? "running" : "not running"));
            useGuard();
            paint();
        }, "Blocked", "off", "Allowed", "on");
        if (guard() && !Catcher.canTouch()) l.addView(small("Send every gesture to the Mac…", () -> openHelp(false)), ui.at(Ui.FILL, Ui.WRAP, 0, 0, 8));
        if (mac.get("sound") instanceof Boolean) {
            choice(l, "Sound plays on", mac.get("sound").toString(), v -> set("sound", v.equals("true")), "Mac", "false", "This device", "true");
            choice(l, "Clipboard", String.valueOf(mac.get("clip")), v -> set("clip", v.equals("true")), "Shared with Mac", "true", "Separate", "false");
        }
        l.addView(new View(this), ui.at(Ui.FILL, ui.px(8), 0, 0, 0));
        boolean keysOn = prefs.getBoolean("keys", false) && !prefs.getBoolean("keysAway", false);
        l.addView(small(keysOn ? "Hide Mac keys" : "Show Mac keys", () -> {
            prefs.edit().putBoolean("keys", !keysOn).putBoolean("keysAway", false).apply();
            closeSheets();
            paint();
        }), ui.at(Ui.FILL, Ui.WRAP, 0, 0, 8));
        boolean barOn = prefs.getBoolean("bar", false) && !prefs.getBoolean("barAway", false);
        pair(l, small(barOn ? "Remove pen bar" : "Show pen bar", () -> {
            prefs.edit().putBoolean("bar", !barOn).putBoolean("barAway", false).apply();
            closeSheets();
            paint();
        }), small("Edit pen bar", () -> {
            if (!(mac.get("app") instanceof String)) return;
            openEditor(false);
        }));
        pair(l, small("Send files", this::pickFiles), small("Test pen button", () -> openHelp(true)));
        pair(l, small("Keyboard", () -> { closeSheets(); showKeys(true); }), small("Leave", this::leave));
        stats = ui.text("", 13, Ui.SOFT);
        l.addView(stats, ui.at(Ui.FILL, Ui.WRAP, 0, 2, 10));
        paintStats();
        fill(panel, l);
    }

    private TextView small(String name, Runnable click) {
        TextView b = ui.button(name, 15, click);
        b.setMinHeight(ui.px(44));
        b.setPadding(0, 0, 0, 0);
        return b;
    }

    // ---------- magnifying, when used as a trackpad ----------

    private int showW, showH;           // the picture's size before magnifying
    private int picX, picY;             // and where its corner is

    private String zoomName() { return prefs.getString("zoom", "1"); }

    @Override public void pointer(double x, double y) { look(); }

    /** The picture follows the pointer once it is larger than the screen. */
    private void look() {
        float z = 1;
        if (gestures.pad) try { z = Float.parseFloat(zoomName()); } catch (NumberFormatException ignored) { }
        int sw = roomW(), sh = roomH();
        float w = showW * z, h = showH * z;
        // Magnified, it is centred in its room and follows the pointer; otherwise it stays where layoutPicture put it.
        float cx = w > sw ? room[0] + sw / 2f + shift(gestures.spotX(), w, sw) : picX + showW / 2f;
        float cy = h > sh ? room[2] + sh / 2f + shift(gestures.spotY(), h, sh) : picY + showH / 2f;
        picture.setScaleX(z);
        picture.setScaleY(z);
        picture.setTranslationX(cx - (picX + showW / 2f));
        picture.setTranslationY(cy - (picY + showH / 2f));
        // Where the picture's corners are now, also outside the screen, measured from the screen's corner.
        gestures.left = (cx - w / 2) / ui.dp;
        gestures.top = (cy - h / 2) / ui.dp;
        gestures.width = Math.max(1, w / ui.dp);
        gestures.height = Math.max(1, h / ui.dp);
        gestures.screen = (root.getWidth() > 0 ? root.getWidth() : stage.getWidth()) / ui.dp;
    }

    private static float shift(double at, float size, float room) {
        float most = Math.max(0, (size - room) / 2);
        return (float) -Math.max(-most, Math.min(most, (at - 0.5) * size));
    }

    private void set(String what, boolean on) {
        link.send(Json.of("t", "set", "k", what, "v", on));
        mac.put(what, on);
        if (what.equals("sound")) hear(on);
        paintPanel();
    }

    // ---------- gestures and pen button, explained ----------

    private void openHelp(boolean pen) {
        closeSheets();
        testing = pen;
        heard = null;
        help.setVisibility(View.VISIBLE);
        paintHelp();
    }

    private void paintHelp() {
        LinearLayout l = ui.stack(true);
        l.setPadding(ui.px(24), ui.px(24), ui.px(24), ui.px(24));
        boolean has = hasCatcher(), on = Catcher.canTouch();
        String head, body, sure = null;
        Runnable act = null;
        if (testing) {
            head = heard == null ? "Press the button on your pen" : "Your pen button works";
            body = heard == null ? "Press it once now. If nothing changes here, hold the pen just above the screen and press again.\n\nStill nothing? Then the tablet is keeping the button for itself. In the tablet’s Settings, open the Lenovo Pen page and turn on remote control mode, or change what the button does there, then try again." + (hasCatcher() && !on ? " Sending every gesture to the Mac also lets Tabside hear the button sooner." : "")
                : "Received " + heard + ". Choose what it does under Pen button in the controls. Hold it while you draw, or press it once: Right click happens where the pen last was, and Eraser and Pan stay on until the next press.";
        } else if (on) {
            head = "Every gesture goes to your Mac";
            body = "While the Mac’s picture is on screen the tablet’s own swipes are off. To leave Tabside, open the controls from the handle on the left edge and tap Leave.";
        } else if (!has) {
            head = "The tablet takes some gestures first";
            body = Build.VERSION.SDK_INT < Catcher.NEEDS ? "Taking them over needs Android 14 or later."
                : "This version of Tabside cannot stop it. The version called Tabside-Gestures.apk, on the same download page, can.";
            body += "\n\nAnother way: swipe with one finger starting on the handle at the left edge. Up opens Mission Control, down shows the app’s windows, left and right change spaces.";
        } else if (catcherAllowed()) {
            head = "Switch Tabside off and on once";
            body = "Tabside is allowed to take over gestures, but Android has stopped that part of it. Tap Open settings, open Tabside, switch it off and then on again.";
            sure = "Open settings";
            act = () -> open(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
        } else {
            head = "Send every gesture to your Mac";
            body = "The tablet acts on three-finger swipes before Tabside sees them. Android lets you change that with one switch:\n\n1. Tap Open settings.\n2. Open Tabside, under Downloaded or Installed apps.\n3. Switch it on and tap Allow.\n\nIf the switch is greyed out, tap App info below, then the three dots at the top right, then Allow restricted settings, and try again.\n\nTabside uses this only while your Mac’s picture is on screen, and cannot read other apps. If you would rather leave gestures to the tablet, choose Allowed in the controls and this will not come up again.";
            sure = "Open settings";
            act = () -> open(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
        }
        TextView h = ui.text(head, 22, Ui.TEXT);
        h.setTypeface(Typeface.DEFAULT_BOLD);
        l.addView(h);
        TextView b = ui.text(body, 16, Ui.SOFT);
        b.setLineSpacing(0, 1.2f);
        l.addView(b, ui.at(Ui.FILL, Ui.WRAP, 0, 0, 10));
        LinearLayout r = ui.stack(false);
        if (act != null) {
            r.addView(ui.strong(sure, act));
            r.addView(ui.button("App info", 16, () -> open(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName())))), ui.at(Ui.WRAP, Ui.WRAP, 0, 8, 0));
        }
        r.addView(ui.button(act != null ? "Not now" : "Done", 16, () -> { closeSheets(); paint(); }), ui.at(Ui.WRAP, Ui.WRAP, 0, act != null ? 8 : 0, 0));
        l.addView(r, ui.at(Ui.FILL, Ui.WRAP, 0, 0, 20));
        fill(help, l);
    }

    private String editing = "";

    private void paintEditor() {
        boolean keys = editing.equals(KEYS);
        if (!keys && !editing.equals(mac.get("app"))) { closeSheets(); return; }     // you switched to another app on the Mac
        String items = keys ? prefs.getString("keysItems", Bar.MAC_KEYS) : Json.str(mac.get("bar"), "");
        List<String> chosen = java.util.Arrays.asList(items.split(","));
        LinearLayout l = ui.stack(true);
        l.setPadding(ui.px(20), ui.px(20), ui.px(20), ui.px(20));
        TextView h = ui.text(keys ? "Mac keys" : "Pen bar for " + Json.str(mac.get("appName"), "this app"), 20, Ui.TEXT);
        h.setTypeface(Typeface.DEFAULT_BOLD);
        l.addView(h);
        l.addView(ui.text(keys ? "Tap to add or remove. These stay the same in every Mac app, and are kept on this tablet."
            : "Tap to add or remove. Each Mac app keeps its own set. Tap Shift, Option, Cmd or Pan once to keep it on, or hold it down while you draw.", 15, Ui.SOFT), ui.at(Ui.FILL, Ui.WRAP, 0, 0, 4));
        // In the strip, in order: each can move earlier or later, or come out.
        List<String> order = new ArrayList<>();
        for (String id : chosen) if (Bar.ACTIONS.containsKey(id)) order.add(id);
        l.addView(ui.text(order.isEmpty() ? "The strip is empty" : "In the strip, in this order", 14, Ui.SOFT), ui.at(Ui.FILL, Ui.WRAP, 0, 0, 16));
        for (int k = 0; k < order.size(); k++) {
            String id = order.get(k);
            int at = k;
            LinearLayout line = ui.stack(false);
            line.setGravity(Gravity.CENTER_VERTICAL);
            line.setBackground(ui.box(Ui.BUTTON, 12, 0));
            line.setPadding(ui.px(14), 0, 0, 0);
            line.addView(ui.text(Bar.ACTIONS.get(id)[0], 15, Ui.TEXT), ui.at(0, Ui.WRAP, 1, 0, 0));
            TextView up = ui.button("↑", 16, () -> barItems(join(moved(order, at, -1)))), down = ui.button("↓", 16, () -> barItems(join(moved(order, at, 1))));
            up.setEnabled(at > 0);
            down.setEnabled(at < order.size() - 1);
            up.setAlpha(at > 0 ? 1 : 0.3f);
            down.setAlpha(at < order.size() - 1 ? 1 : 0.3f);
            line.addView(up, ui.at(ui.px(52), Ui.WRAP, 0, 0, 0));
            line.addView(down, ui.at(ui.px(52), Ui.WRAP, 0, 4, 0));
            line.addView(ui.button("✕", 15, () -> barItems(Bar.toggled(join(order), id))), ui.at(ui.px(52), Ui.WRAP, 0, 4, 0));
            up.setContentDescription("Earlier");
            down.setContentDescription("Later");
            l.addView(line, ui.at(Ui.FILL, Ui.WRAP, 0, 0, 6));
        }
        // Everything else, to add at the end.
        l.addView(ui.text("Add", 14, Ui.SOFT), ui.at(Ui.FILL, Ui.WRAP, 0, 0, 16));
        LinearLayout row = null;
        int i = 0;
        for (Map.Entry<String, String[]> e : Bar.ACTIONS.entrySet()) {
            if (order.contains(e.getKey())) continue;
            if (i % 5 == 0) { row = ui.stack(false); l.addView(row, ui.at(Ui.FILL, Ui.WRAP, 0, 0, i == 0 ? 8 : 8)); }
            TextView b = ui.button(e.getValue()[0], 14, () -> barItems(join(order) + (order.isEmpty() ? "" : ",") + e.getKey()));
            b.setPadding(0, 0, 0, 0);
            row.addView(b, ui.at(0, Ui.WRAP, 1, i++ % 5 == 0 ? 0 : 8, 0));
        }
        while (row != null && i % 5 != 0) { row.addView(new View(this), ui.at(0, 1, 1, 8, 0)); i++; }      // keep the last row's buttons the same size
        LinearLayout r = ui.stack(false);
        r.addView(ui.button("Reset", 15, () -> {
            if (keys) { prefs.edit().remove("keysItems").apply(); paint(); } else link.send(Json.of("t", "bar", "app", editing, "items", "default"));
        }), ui.at(0, Ui.WRAP, 1, 0, 0));
        r.addView(ui.button("Done", 15, this::closeSheets), ui.at(0, Ui.WRAP, 1, 8, 0));
        l.addView(r, ui.at(Ui.FILL, Ui.WRAP, 0, 0, 20));
        fill(editor, l);
    }

    /** The pen bar's buttons belong to the Mac app in front, and the Mac keeps them. The Mac keys are the same everywhere and kept here. */
    private void openEditor(boolean keys) {
        editing = keys ? KEYS : Json.str(mac.get("app"), "");
        prefs.edit().putBoolean(keys ? "keys" : "bar", true).putBoolean(keys ? "keysAway" : "barAway", false).apply();
        closeSheets();
        editor.setVisibility(View.VISIBLE);
        paint();
    }

    private static final String KEYS = "\u0000keys";      // no Mac app is called that

    private static String join(List<String> l) { return String.join(",", l); }

    private static List<String> moved(List<String> l, int at, int by) {
        List<String> m = new ArrayList<>(l);
        String x = m.remove(at);
        m.add(Math.max(0, Math.min(m.size(), at + by)), x);
        return m;
    }

    private void barItems(String items) {
        if (editing.equals(KEYS)) { prefs.edit().putString("keysItems", items).apply(); paint(); return; }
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
        catchTouches();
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
        return live && (penKey(e) || hardKey(e)) || super.dispatchKeyEvent(e);
    }

    @SuppressWarnings("deprecation")
    @Override public void onBackPressed() {
        if (scan != null) closeScan();
        else if (coverBox().getVisibility() == View.VISIBLE) super.onBackPressed();
        else if (keys.getVisibility() == View.VISIBLE) showKeys(false);
        else if (editor.getVisibility() == View.VISIBLE || help.getVisibility() == View.VISIBLE) closeSheets();
        else if (panel.getVisibility() == View.VISIBLE || guard()) togglePanel();             // a stray edge swipe should not throw you out of the picture
        else leave();
    }

    // ---------- every half second ----------

    private int ticks, seenShown, seenGot, tries, statShown, secondShown, fps;
    private long seenAt;

    private void tick() {
        main.postDelayed(this::tick, 500);
        ticks++;
        boolean live = state.equals("open") && cfgW > 0;
        long late = link.beat();
        worst = Math.max(worst, late);
        if (late > 1200 != slow) { slow = late > 1200; paintNote(); }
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
        if (ticks % 20 == 0 && live) reportTouches();
        if (ticks % 20 == 0 && live) {
            link.send(Json.of("t", "stats", "player", "app", "fps", Math.round((video.shown - statShown) / 10f), "delay", Math.round(video.delay), "link", Math.round(link.rtt), "late", worst, "via", radio()));
            worst = 0;
            statShown = video.shown;
        }
    }

    /** What carries the picture, in a few words: a slow picture is nearly always slow Wi-Fi. */
    @SuppressWarnings("deprecation")
    private String radio() {
        if ("localhost".equals(link.via())) return "cable";
        WifiManager w = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        WifiInfo i = w == null ? null : w.getConnectionInfo();
        if (i == null || i.getFrequency() <= 0) return "network";
        int f = i.getFrequency(), r = i.getRssi();
        return String.format(Locale.ROOT, "%s GHz Wi-Fi, %s signal (%d dBm), %d Mbit/s", f < 3000 ? "2.4" : f < 5925 ? "5" : "6", r > -60 ? "strong" : r > -70 ? "fair" : "weak", r, i.getLinkSpeed());
    }

    private void paintStats() {
        if (stats != null) stats.setText(String.format(Locale.ROOT, "%d × %d, %d fps, %d ms link, %d ms to show\n%s", cfgW, cfgH, fps, Math.round(link.rtt), Math.max(0, Math.round(video.delay)), radio()));
    }
}
