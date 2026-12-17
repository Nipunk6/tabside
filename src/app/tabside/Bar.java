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

/** The pen bar: shortcut buttons chosen per Mac app. The same list as web/bar.js. */
@SuppressLint("ViewConstructor")
final class Bar extends LinearLayout {
    interface Out { void send(Map<String, Object> m); }

    /** Name on the button, key, then meta, shift, ctrl or hold. */
    static final Map<String, String[]> ACTIONS = new LinkedHashMap<>();
    private static final Set<String> REPEAT = new HashSet<>(Arrays.asList("smaller", "bigger", "undo", "redo", "zoomin", "zoomout", "delete", "back", "next"));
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
    }

    private final Ui ui;
    private final Out out;
    private final SharedPreferences saved;
    private final Map<String, TextView> latched = new LinkedHashMap<>();
    private String items;
    private boolean folded;

    Bar(Context c, Ui ui, Out out, SharedPreferences saved) {
        super(c);
        this.ui = ui;
        this.out = out;
        this.saved = saved;
        setOrientation(VERTICAL);
        setPadding(ui.px(4), ui.px(4), ui.px(4), ui.px(4));
        setBackground(ui.box(0xE612151B, 16, Ui.LINE));
        addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> { if (b - t != ob - ot) post(this::place); });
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

    void show(String list) {
        boolean away = saved.getBoolean("barAway", false);
        if (list.equals(items) && away == folded) return;
        release();
        items = list;
        folded = away;
        removeAllViews();
        if (away) {
            TextView tab = fold(saved.getBoolean("barLeft", false) ? "›" : "‹", "Show the pen bar", false);
            tab.setTextSize(22);
            addView(tab, new LayoutParams(ui.px(28), ui.px(64)));
            post(this::place);
            return;
        }
        addView(grip(), new LayoutParams(ui.px(64), ui.px(28)));
        int n = 0;
        for (String id : list.split(",")) if (ACTIONS.containsKey(id)) n++;
        // Shrink the buttons rather than run off the screen.
        int room = getResources().getDisplayMetrics().heightPixels - ui.px(28 + 24 + 38), each = Math.max(ui.px(34), Math.min(ui.px(52), room / Math.max(1, n) - ui.px(4)));
        for (String id : list.split(",")) if (ACTIONS.containsKey(id)) {
            LayoutParams p = new LayoutParams(ui.px(64), each);
            p.topMargin = ui.px(4);
            addView(button(id), p);
        }
        LayoutParams p = new LayoutParams(ui.px(64), ui.px(34));
        p.topMargin = ui.px(4);
        addView(fold("Hide", "Hide the pen bar", true), p);
        post(this::place);
    }

    private TextView fold(String text, String says, boolean away) {
        TextView t = ui.button(text, 13, () -> { saved.edit().putBoolean("barAway", away).apply(); show(items); });
        t.setMinHeight(0);
        t.setPadding(0, 0, 0, 0);
        t.setContentDescription(says);
        ui.paint(t, 0, Ui.SOFT);
        return t;
    }

    /** Puts the bar where it was left last time. */
    private void place() {
        if (getHeight() == 0) return;       // not laid out yet; called again when it is
        FrameLayout.LayoutParams p = (FrameLayout.LayoutParams) getLayoutParams();
        int room = ((View) getParent()).getHeight() - getHeight();
        p.gravity = Gravity.TOP | (saved.getBoolean("barLeft", false) ? Gravity.LEFT : Gravity.RIGHT);
        p.leftMargin = ui.px(folded ? 36 : 44);          // beside the controls handle, not on it
        p.rightMargin = ui.px(folded ? 0 : 10);
        p.topMargin = Math.round(Math.max(0, room) * Math.min(1, Math.max(0, saved.getFloat("barAt", 0.5f))));
        setLayoutParams(p);
    }

    @SuppressLint("ClickableViewAccessibility")
    private View grip() {
        FrameLayout f = new FrameLayout(getContext());
        View line = new View(getContext());
        line.setBackground(ui.box(Ui.SOFT, 2, 0));
        f.addView(line, new FrameLayout.LayoutParams(ui.px(28), ui.px(4), Gravity.CENTER));
        f.setContentDescription("Move the bar");
        f.setOnTouchListener((v, e) -> {
            if (e.getActionMasked() != MotionEvent.ACTION_MOVE) return true;
            View all = (View) getParent();
            int[] origin = new int[2];
            all.getLocationOnScreen(origin);
            float room = Math.max(1, all.getHeight() - getHeight());
            saved.edit().putFloat("barAt", Math.min(1, Math.max(0, (e.getRawY() - origin[1] - ui.px(18)) / room)))
                .putBoolean("barLeft", e.getRawX() - origin[0] < all.getWidth() / 2f).apply();
            place();
            return true;
        });
        return f;
    }

    private TextView button(String id) {
        TextView b = ui.button(ACTIONS.get(id)[0], 14, null);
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
