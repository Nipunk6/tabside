package app.tabside;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.Arrays;

/**
 * A strip of shortcut buttons over the picture: the pen bar, chosen per Mac app, or the Mac keys. The same list as web/bar.js.
 * It can be dragged anywhere by its handle, and turned to lie across or stand up.
 */
@SuppressLint("ViewConstructor")
final class Bar extends LinearLayout {
    interface Out { void send(Map<String, Object> m); }

    /** Name on the button, key, then meta, shift, ctrl or hold. */
    static final Map<String, String[]> ACTIONS = new LinkedHashMap<>();
    private static final Set<String> REPEAT = new HashSet<>(Arrays.asList("smaller", "bigger", "undo", "redo", "zoomin", "zoomout", "delete", "back", "next", "dim", "bright", "quieter", "louder"));
    private static final int HOLD_MS = 350;

    private static void add(String id, String... what) { ACTIONS.put(id, what); }

    static {
        add("undo", "Undo", "KeyZ", "meta"); add("redo", "Redo", "KeyZ", "meta", "shift");
        add("smaller", "Size −", "BracketLeft"); add("bigger", "Size +", "BracketRight");
        add("brush", "Brush", "KeyB"); add("eraser", "Eraser", "KeyE");
        add("copy", "Copy", "KeyC", "meta"); add("cut", "Cut", "KeyX", "meta"); add("paste", "Paste", "KeyV", "meta");
        add("all", "All", "KeyA", "meta"); add("delete", "Delete", "Backspace"); add("save", "Save", "KeyS", "meta");
        add("escape", "Esc", "Escape"); add("enter", "Enter", "Enter"); add("back", "Back", "ArrowLeft"); add("next", "Next", "ArrowRight");
        add("zoomin", "Zoom +", "Equal", "meta"); add("zoomout", "Zoom −", "Minus", "meta"); add("fit", "Fit", "Digit0", "meta");
        add("mission", "Mission", "w:up"); add("windows", "Windows", "w:down"); add("desktop", "Desktop", "w:desktop"); add("apps", "Apps", "w:apps");
        add("notes", "Notices", "w:notes"); add("pageback", "◀ Page", "w:back"); add("pagenext", "Page ▶", "w:forward");
        add("spaceleft", "◀ Space", "ArrowLeft", "ctrl"); add("spaceright", "Space ▶", "ArrowRight", "ctrl");
        add("shift", "Shift", "ShiftLeft", "hold"); add("alt", "Option", "AltLeft", "hold"); add("meta", "Cmd", "MetaLeft", "hold");
        add("ctrl", "Control", "ControlLeft", "hold"); add("space", "Pan", "Space", "hold");
        // The Mac's own top row
        add("dim", "☀ −", "BrightnessDown"); add("bright", "☀ +", "BrightnessUp"); add("spotlight", "Search", "Space", "meta");
        add("prevtrack", "◂ Prev", "MediaTrackPrevious"); add("play", "Play", "MediaPlayPause"); add("nexttrack", "Next ▸", "MediaTrackNext");
        add("mute", "Mute", "AudioVolumeMute"); add("quieter", "Vol −", "AudioVolumeDown"); add("louder", "Vol +", "AudioVolumeUp");
        add("shot", "Capture", "Digit5", "meta", "shift");
    }

    /** The strip of Mac keys: the top row of a Mac keyboard, and the gestures a mouse or one hand cannot make. Same as web/bar.js. */
    static final String MAC_KEYS = "escape,dim,bright,mission,spotlight,apps,prevtrack,play,nexttrack,mute,quieter,louder,spaceleft,spaceright,windows,desktop,notes,shot";

    private final Ui ui;
    private final Out out;
    private final SharedPreferences saved;
    private final Map<String, TextView> latched = new LinkedHashMap<>();
    private final String name, tab;
    private final boolean acrossFirst;
    private float x, y;                 // share of the free room to the left of it and above it
    private String items;
    private boolean folded, across;

    /** name: what its settings are saved under ("bar" for the pen bar); tab: the word on it while folded away. */
    Bar(Context c, Ui ui, Out out, SharedPreferences saved, String name, String tab, boolean acrossFirst, float x0, float y0) {
        super(c);
        this.ui = ui;
        this.out = out;
        this.saved = saved;
        this.name = name;
        this.tab = tab;
        this.acrossFirst = acrossFirst;
        // The pen bar used to keep only its side and height.
        if (name.equals("bar") && !saved.contains("barX")) { x0 = saved.getBoolean("barLeft", false) ? 0 : 1; y0 = saved.getFloat("barAt", 0.5f); }
        x = saved.getFloat(name + "X", x0);
        y = saved.getFloat(name + "Y", y0);
        setPadding(ui.px(4), ui.px(4), ui.px(4), ui.px(4));
        setBackground(ui.box(0xE612151B, 16, Ui.LINE));
        addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> { if (b - t != ob - ot || r - l != or - ol) post(this::place); });
    }

    private boolean has(String id, String what) {
        String[] a = ACTIONS.get(id);
        for (int i = 2; i < a.length; i++) if (a[i].equals(what)) return true;
        return false;
    }

    private void key(String id, boolean down) {
        String code = ACTIONS.get(id)[1];
        if (code.startsWith("w:")) { if (down) out.send(Json.of("t", "w", "d", code.substring(2))); return; }       // a trackpad gesture, not a key
        out.send(Json.of("t", "k", "code", ACTIONS.get(id)[1], "down", down, "meta", has(id, "meta"), "shift", has(id, "shift"), "ctrl", has(id, "ctrl")));
    }

    private LayoutParams size(int w, int h, boolean gap) {
        LayoutParams p = new LayoutParams(w, h);
        if (gap && across) p.leftMargin = ui.px(4); else if (gap) p.topMargin = ui.px(4);
        return p;
    }

    void show(String list) {
        boolean away = saved.getBoolean(name + "Away", false), turned = saved.getBoolean(name + "Across", acrossFirst);
        if (list.equals(items) && away == folded && turned == across) return;
        release();
        items = list;
        folded = away;
        across = turned;
        removeAllViews();
        setOrientation(across ? HORIZONTAL : VERTICAL);
        if (away) {
            TextView t = fold(tab, tab.equals("Pen") ? "Show the pen bar" : "Show the Mac keys", false);
            t.setPadding(ui.px(14), 0, ui.px(14), 0);
            ui.paint(t, 0, Ui.TEXT);
            addView(t, new LayoutParams(LayoutParams.WRAP_CONTENT, ui.px(44)));
            post(this::place);
            return;
        }
        View grip = grip();
        addView(grip, across ? size(ui.px(24), ui.px(48), false) : size(ui.px(72), ui.px(26), false));
        int n = 0;
        for (String id : list.split(",")) if (ACTIONS.containsKey(id)) n++;
        // Shrink the buttons rather than run off the screen.
        android.util.DisplayMetrics d = getResources().getDisplayMetrics();
        int each;
        if (across) each = Math.max(ui.px(38), Math.min(ui.px(72), (d.widthPixels - ui.px(24 + 40 + 44 + 28)) / Math.max(1, n) - ui.px(4)));
        else each = Math.max(ui.px(30), Math.min(ui.px(52), (d.heightPixels - ui.px(26 + 34 + 34 + 28)) / Math.max(1, n) - ui.px(4)));
        for (String id : list.split(",")) if (ACTIONS.containsKey(id)) addView(button(id), across ? size(each, ui.px(48), true) : size(ui.px(72), each, true));
        TextView turn = small(across ? "↕" : "↔", across ? "Stand it up" : "Lay it across", () -> { saved.edit().putBoolean(name + "Across", !across).apply(); show(items); });
        turn.setTextSize(18);
        addView(turn, across ? size(ui.px(40), ui.px(48), true) : size(ui.px(72), ui.px(34), true));
        addView(fold("Hide", "Fold it away", true), across ? size(ui.px(44), ui.px(48), true) : size(ui.px(72), ui.px(34), true));
        post(this::place);
    }

    private TextView fold(String text, String says, boolean away) {
        return small(text, says, () -> { saved.edit().putBoolean(name + "Away", away).apply(); show(items); });
    }

    /** A quiet button that also moves the strip when dragged. */
    private TextView small(String text, String says, Runnable tap) {
        TextView t = ui.button(text, 13, null);
        t.setOnTouchListener(mover(tap));
        t.setMinHeight(0);
        t.setPadding(0, 0, 0, 0);
        t.setContentDescription(says);
        ui.paint(t, 0, Ui.SOFT);
        return t;
    }

    /** Puts it where it was left last time, keeping the same share of the free room when the screen turns. */
    void place() {
        View all = (View) getParent();
        if (getWidth() == 0 || all == null) return;       // not laid out yet; called again when it is
        FrameLayout.LayoutParams p = (FrameLayout.LayoutParams) getLayoutParams();
        int m = ui.px(6), left = m + Math.round(Math.max(0, all.getWidth() - getWidth() - 2 * m) * Math.min(1, Math.max(0, x)));
        int top = m + Math.round(Math.max(0, all.getHeight() - getHeight() - 2 * m) * Math.min(1, Math.max(0, y)));
        if (p.gravity == (Gravity.TOP | Gravity.LEFT) && p.leftMargin == left && p.topMargin == top && p.rightMargin == 0) return;
        p.gravity = Gravity.TOP | Gravity.LEFT;
        p.leftMargin = left;
        p.topMargin = top;
        p.rightMargin = 0;
        setLayoutParams(p);
    }

    /** Dragging moves the whole strip, anywhere. A tap without a drag does the button's own job, if it has one. */
    @SuppressLint("ClickableViewAccessibility")
    private OnTouchListener mover(Runnable tap) {
        return new OnTouchListener() {
            float dx, dy, sx, sy;
            boolean moved;

            @Override public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN: {
                        int[] me = new int[2];
                        getLocationOnScreen(me);
                        dx = e.getRawX() - me[0];
                        dy = e.getRawY() - me[1];
                        sx = e.getRawX();
                        sy = e.getRawY();
                        moved = false;
                        v.setPressed(true);
                        return true;
                    }
                    case MotionEvent.ACTION_MOVE: {
                        if (!moved && Math.hypot(e.getRawX() - sx, e.getRawY() - sy) < ui.px(8)) return true;
                        moved = true;
                        v.setPressed(false);
                        View all = (View) getParent();
                        int[] o = new int[2];
                        all.getLocationOnScreen(o);
                        int m = ui.px(6);
                        x = Math.min(1, Math.max(0, (e.getRawX() - o[0] - dx - m) / Math.max(1, all.getWidth() - getWidth() - 2 * m)));
                        y = Math.min(1, Math.max(0, (e.getRawY() - o[1] - dy - m) / Math.max(1, all.getHeight() - getHeight() - 2 * m)));
                        place();
                        return true;
                    }
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        v.setPressed(false);
                        if (moved) saved.edit().putFloat(name + "X", x).putFloat(name + "Y", y).apply();
                        else if (tap != null && e.getActionMasked() == MotionEvent.ACTION_UP) tap.run();
                        return true;
                    default:
                        return true;
                }
            }
        };
    }

    private View grip() {
        FrameLayout f = new FrameLayout(getContext());
        View line = new View(getContext());
        line.setBackground(ui.box(Ui.SOFT, 2, 0));
        f.addView(line, across ? new FrameLayout.LayoutParams(ui.px(4), ui.px(28), Gravity.CENTER) : new FrameLayout.LayoutParams(ui.px(28), ui.px(4), Gravity.CENTER));
        f.setContentDescription("Drag to move");
        f.setOnTouchListener(mover(null));
        return f;
    }

    private TextView button(String id) {
        TextView b = ui.button(ACTIONS.get(id)[0], 13, null);
        b.setMinHeight(0);
        b.setPadding(0, 0, 0, 0);
        boolean hold = has(id, "hold");
        b.setOnTouchListener(new OnTouchListener() {
            long at;
            final Runnable again = new Runnable() {
                @Override public void run() { key(id, false); key(id, true); b.postDelayed(this, 90); }
            };

            @SuppressLint("ClickableViewAccessibility")
            @Override public boolean onTouch(View v, MotionEvent e) {
                int a = e.getActionMasked();
                if (a == MotionEvent.ACTION_DOWN) {
                    at = SystemClock.uptimeMillis();
                    ui.paint(b, Ui.GO, Ui.ON_GO);
                    if (!hold || !latched.containsKey(id)) key(id, true);
                    if (REPEAT.contains(id)) b.postDelayed(again, 450);
                } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                    b.removeCallbacks(again);
                    // A quick tap keeps a modifier on until the next tap. Holding it works like a real key.
                    boolean quick = a == MotionEvent.ACTION_UP && SystemClock.uptimeMillis() - at < HOLD_MS;
                    if (hold && quick && !latched.containsKey(id)) { latched.put(id, b); return true; }
                    latched.remove(id);
                    key(id, false);
                    ui.paint(b, Ui.BUTTON, Ui.TEXT);
                }
                return true;
            }
        });
        return b;
    }

    void release() {
        for (Map.Entry<String, TextView> e : latched.entrySet()) { key(e.getKey(), false); ui.paint(e.getValue(), Ui.BUTTON, Ui.TEXT); }
        latched.clear();
    }

    static String toggled(String list, String id) {
        StringBuilder b = new StringBuilder();
        boolean had = false;
        List<String> now = Arrays.asList(list.split(","));
        for (String x : now) {
            if (x.isEmpty()) continue;
            if (x.equals(id)) { had = true; continue; }
            b.append(b.length() > 0 ? "," : "").append(x);
        }
        if (!had) b.append(b.length() > 0 ? "," : "").append(id);
        return b.toString();
    }
}
