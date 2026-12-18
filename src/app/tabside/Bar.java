package app.tabside;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.drawable.GradientDrawable;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * A strip of icon buttons along one edge of the screen: the pen bar, chosen per Mac app, or the Mac keys. The same list
 * as web/bar.js. It sits on the left, right, top or bottom, and the picture makes room for it, so nothing is covered.
 */
@SuppressLint("ViewConstructor")
final class Bar extends ViewGroup {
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
        add("spaceleft", "◀ Space", "w:right"); add("spaceright", "Space ▶", "w:left");      // a swipe to the left pulls in the space on the right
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

    static final String[] EDGES = {"left", "right", "top", "bottom"};
    /** Button sizes to choose from, in dp. */
    private static final int[] SIZES = {30, 36, 44, 52, 60};
    private static final int GAP = 4, PAD = 5, MARGIN = 6;

    private final Ui ui;
    private final Out out;
    private final SharedPreferences saved;
    private final String name, tab, title;
    private final Runnable changed, moved, edit;
    private final Map<String, Cell> latched = new LinkedHashMap<>();
    private String items = "", edge, drawn;
    private int size, per = 1;
    private boolean folded, setting;
    private final boolean words;      // its keys say what they do in words, rather than with icons

    /** name: what its settings are saved under ("bar" for the pen bar); tab: the icon left when folded away. */
    Bar(Context c, Ui ui, Out out, SharedPreferences saved, String name, String tab, String title, String edge, boolean words, Runnable changed, Runnable moved, Runnable edit) {
        super(c);
        this.ui = ui;
        this.out = out;
        this.saved = saved;
        this.name = name;
        this.tab = tab;
        this.title = title;
        this.changed = changed;
        this.moved = moved;
        this.edit = edit;
        this.words = words;
        String was = saved.getString(name + "Edge", name.equals("bar") && saved.getBoolean("barLeft", false) ? "left" : edge);
        this.edge = Arrays.asList(EDGES).contains(was) ? was : edge;
        size = Math.max(0, Math.min(SIZES.length - 1, saved.getInt(name + "Size", 2)));
        // Glass: light from the top left over a dark tint, and a thin bright rim.
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[] {0x5C3A404C, 0x8C1C2028});
        g.setStroke(Math.max(1, ui.px(1)), 0x30FFFFFF);
        setBackground(g);
        setClipToPadding(false);
        setElevation(ui.px(8));
    }

    boolean across() { return edge.equals("top") || edge.equals("bottom"); }
    String edge() { return edge; }
    boolean folded() { return saved.getBoolean(name + "Away", false); }
    private int button() { return ui.px(folded ? Math.min(36, SIZES[size]) : SIZES[size]); }
    /** A button with words is wider than it is tall. */
    private int cellW() { return words && !folded ? Math.round(button() * 1.6f) : button(); }

    /** What goes in it: the buttons, or the choices for where it sits and how big it is. Each is {what, icon, says}. */
    private List<String[]> cells() {
        List<String[]> l = new ArrayList<>();
        if (folded) { l.add(new String[] {"open", tab, "Show the " + title}); return l; }
        if (setting) {
            l.add(new String[] {"grip", "grip", "Drag to another edge"});
            for (String e : EDGES) l.add(new String[] {"edge:" + e, "to" + e, "Put it on the " + e});
            l.add(new String[] {"smaller", "minus", "Smaller buttons"});
            l.add(new String[] {"bigger", "plus", "Bigger buttons"});
            l.add(new String[] {"change", "edit", "Choose its buttons"});
            l.add(new String[] {"fold", "hide", "Hide it"});
            l.add(new String[] {"done", "done", "Done"});
            return l;
        }
        l.add(new String[] {"grip", "grip", "Drag to another edge"});
        for (String id : items.split(",")) if (ACTIONS.containsKey(id)) l.add(new String[] {"key:" + id, id, ACTIONS.get(id)[0]});
        l.add(new String[] {"set", "more", "Place, size and hide"});
        return l;
    }

    /** {buttons per line, lines, thickness, length} along an edge this long, in pixels. */
    private int[] measure(int length) {
        int n = folded ? 1 : Math.max(cells().size(), 10), b = across() ? cellW() : button(), t = across() ? button() : cellW(), gap = ui.px(GAP), pad = ui.px(PAD);
        // Opening the choices does not change its thickness, so the picture does not jump.
        int per = Math.max(3, (length - 2 * ui.px(MARGIN) - 2 * pad + gap) / (b + gap));
        int lines = (n + per - 1) / per, inLine = Math.min(cells().size(), per);
        return new int[] {per, lines, lines * t + (lines - 1) * gap + 2 * pad, inLine * b + (inLine - 1) * gap + 2 * pad};
    }

    /** Room it keeps for itself on its edge. A folded strip keeps none: its small tab sits over the corner of the picture. */
    int band(int length) { return getVisibility() != VISIBLE || folded ? 0 : measure(length)[2] + 2 * ui.px(MARGIN); }

    void show(String list) {
        if (!list.equals(items)) { release(); items = list; }
        draw();
    }

    private void draw() {
        folded = folded();
        String key = items + "|" + folded + "|" + setting + "|" + size + "|" + edge;
        if (key.equals(drawn)) return;
        drawn = key;
        removeAllViews();
        for (String[] c : cells()) addView(cell(c[0], c[1], c[2]));
        setAlpha(folded ? 0.75f : 1);
        changed.run();
    }

    /** Puts it on its edge: offset from the edge, centred along the given stretch (pixels from the window's corner). */
    void place(int from, int offset, int length, int width, int height) {
        if (getVisibility() != VISIBLE) return;
        int[] m = measure(length);
        per = m[0];
        int w = across() ? m[3] : m[2], h = across() ? m[2] : m[3], margin = ui.px(MARGIN);
        int along = folded ? from + length - m[3] - margin : from + (length - m[3]) / 2;
        int x = edge.equals("left") ? offset + margin : edge.equals("right") ? width - offset - margin - w : along;
        int y = edge.equals("top") ? offset + margin : edge.equals("bottom") ? height - offset - margin - h : along;
        ((GradientDrawable) getBackground()).setCornerRadius(button() * 0.42f + ui.px(5));
        FrameLayout.LayoutParams p = (FrameLayout.LayoutParams) getLayoutParams();
        if (p.width == w && p.height == h && p.leftMargin == x && p.topMargin == y && p.gravity == (Gravity.TOP | Gravity.LEFT)) { requestLayout(); return; }
        p.width = w;
        p.height = h;
        p.leftMargin = x;
        p.topMargin = y;
        p.rightMargin = p.bottomMargin = 0;
        p.gravity = Gravity.TOP | Gravity.LEFT;
        setLayoutParams(p);
    }

    @Override protected void onMeasure(int ws, int hs) {
        int w = cellW(), h = button();
        for (int i = 0; i < getChildCount(); i++) getChildAt(i).measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY));
        setMeasuredDimension(MeasureSpec.getSize(ws), MeasureSpec.getSize(hs));
    }

    @Override protected void onLayout(boolean changed, int l, int t, int r, int bottom) {
        int w = cellW(), h = button(), gap = ui.px(GAP), pad = ui.px(PAD);
        for (int i = 0; i < getChildCount(); i++) {
            int line = i / per, at = i % per;
            int x = pad + (across() ? at : line) * (w + gap), y = pad + (across() ? line : at) * (h + gap);
            getChildAt(i).layout(x, y, x + w, y + h);
        }
    }

    private void setSize(int step) {
        int s = Math.max(0, Math.min(SIZES.length - 1, size + step));
        if (s == size) return;
        size = s;
        saved.edit().putInt(name + "Size", s).apply();
        draw();
        moved.run();
    }

    private void setEdge(String e) {
        if (e.equals(edge)) { changed.run(); return; }
        edge = e;
        saved.edit().putString(name + "Edge", e).apply();
        draw();
        moved.run();
    }

    /** Out of the way without switching it off: only a small tab stays. */
    void fold(boolean away) {
        setting = false;
        saved.edit().putBoolean(name + "Away", away).apply();
        draw();
        moved.run();
    }

    // ---------- buttons ----------

    /** Reads an icon path from Icons: only M, L, C and Z, as icons/make.py writes them. */
    static void readPath(String d, Path p) {
        p.reset();
        int i = 0, n = d.length();
        char op = 'M';
        float[] v = new float[6];
        while (i < n) {
            char ch = d.charAt(i);
            if (Character.isLetter(ch)) { op = ch; i++; if (op == 'Z') { p.close(); } continue; }
            int need = op == 'C' ? 6 : 2;
            for (int k = 0; k < need; k++) {
                while (i < n && (d.charAt(i) == ' ' || d.charAt(i) == ',')) i++;
                int s = i;
                if (i < n && (d.charAt(i) == '-' || d.charAt(i) == '+')) i++;
                while (i < n && (Character.isDigit(d.charAt(i)) || d.charAt(i) == '.' || d.charAt(i) == 'e')) i++;
                v[k] = Float.parseFloat(d.substring(s, i));
            }
            if (op == 'M') { p.moveTo(v[0], v[1]); op = 'L'; }
            else if (op == 'L') p.lineTo(v[0], v[1]);
            else if (op == 'C') p.cubicTo(v[0], v[1], v[2], v[3], v[4], v[5]);
            while (i < n && (d.charAt(i) == ' ' || d.charAt(i) == ',')) i++;
        }
    }


    /** One square button with an icon. */
    final class Cell extends View {
        private final String[] picture;
        private final Paint pen = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final GradientDrawable face = new GradientDrawable();
        private final Path path = new Path();
        String label;                   // drawn instead of the icon, on a strip that uses words
        boolean quiet, on, held;

        Cell(String icon, String says) {
            super(Bar.this.getContext());
            picture = Icons.ALL.get(icon);
            setContentDescription(says);
            setClickable(true);
            setBackground(face);
            pen.setStrokeCap(Paint.Cap.ROUND);
            pen.setStrokeJoin(Paint.Join.ROUND);
        }

        /** Pressed or not. The background is set here, never while drawing: that would ask for another drawing, for ever. */
        void look(boolean held) {
            this.held = held;
            face.setColor(held ? Ui.GO : on ? 0x3DFFFFFF : quiet ? 0 : 0x12FFFFFF);
            face.setStroke(quiet || held ? 0 : Math.max(1, ui.px(1)), 0x10FFFFFF);
            invalidate();
        }

        @Override protected void onSizeChanged(int w, int h, int ow, int oh) { face.setCornerRadius(Math.min(w, h) * 0.32f); look(held); }

        @Override protected void onDraw(Canvas c) {
            float b = Math.min(getWidth(), getHeight());
            super.onDraw(c);
            if (label != null) {
                pen.setStyle(Paint.Style.FILL);
                pen.setColor(held ? Ui.ON_GO : 0xFFFFFFFF);
                pen.setTextAlign(Paint.Align.CENTER);
                pen.setTextSize(b * 0.3f + ui.px(1));
                String t = label;
                while (t.length() > 1 && pen.measureText(t) > getWidth() - ui.px(6)) t = t.substring(0, t.length() - 1);
                c.drawText(t, getWidth() / 2f, getHeight() / 2f - (pen.descent() + pen.ascent()) / 2, pen);
                return;
            }
            if (picture == null) return;
            int colour = held ? Ui.ON_GO : quiet ? 0xB3FFFFFF : 0xFFFFFFFF;
            if (!isEnabled()) colour = 0x4DFFFFFF;
            float k = b * 0.52f / 24;
            c.save();
            c.translate((getWidth() - 24 * k) / 2, (getHeight() - 24 * k) / 2);
            c.scale(k, k);
            for (String part : picture) {
                readPath(part.substring(1), path);
                pen.setColor(colour);
                pen.setStyle(part.charAt(0) == 'f' ? Paint.Style.FILL : Paint.Style.STROKE);
                pen.setStrokeWidth(1.9f);
                c.drawPath(path, pen);
            }
            c.restore();
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private View cell(String what, String icon, String says) {
        Cell b = new Cell(icon, says);
        if (what.equals("grip") || what.equals("open")) {
            b.quiet = what.equals("grip");
            b.look(false);
            b.setOnTouchListener(mover(what.equals("open") ? () -> fold(false) : null));
            return b;
        }
        if (what.startsWith("key:")) { if (words) b.label = says; b.look(false); return key(b, what.substring(4)); }
        b.quiet = true;
        b.on = what.equals("edge:" + edge);
        b.look(false);
        if ((what.equals("smaller") && size == 0) || (what.equals("bigger") && size == SIZES.length - 1)) b.setEnabled(false);
        // Never rebuilt while a touch on it is still being handled: that comes after.
        b.setOnClickListener(v -> post(() -> {
            if (what.equals("change")) { setting = false; draw(); edit.run(); return; }
            if (what.equals("set")) setting = true;
            else if (what.equals("done")) setting = false;
            else if (what.equals("fold")) { fold(true); return; }
            else if (what.equals("smaller")) setSize(-1);
            else if (what.equals("bigger")) setSize(1);
            else if (what.startsWith("edge:")) setEdge(what.substring(5));
            draw();
        }));
        return b;
    }

    private boolean has(String id, String what) {
        String[] a = ACTIONS.get(id);
        for (int i = 2; i < a.length; i++) if (a[i].equals(what)) return true;
        return false;
    }

    private void press(String id, boolean down) {
        String code = ACTIONS.get(id)[1];
        if (code.startsWith("w:")) { if (down) out.send(Json.of("t", "w", "d", code.substring(2))); return; }       // a trackpad gesture, not a key
        out.send(Json.of("t", "k", "code", code, "down", down, "meta", has(id, "meta"), "shift", has(id, "shift"), "ctrl", has(id, "ctrl")));
    }

    @SuppressLint("ClickableViewAccessibility")
    private View key(Cell b, String id) {
        boolean hold = has(id, "hold");
        if (latched.containsKey(id)) { latched.put(id, b); b.look(true); }
        b.setOnTouchListener(new OnTouchListener() {
            long at;
            final Runnable again = new Runnable() {
                @Override public void run() { press(id, false); press(id, true); b.postDelayed(this, 90); }
            };

            @Override public boolean onTouch(View v, MotionEvent e) {
                int a = e.getActionMasked();
                if (a == MotionEvent.ACTION_DOWN) {
                    at = SystemClock.uptimeMillis();
                    b.look(true);
                    if (!hold || !latched.containsKey(id)) press(id, true);
                    if (REPEAT.contains(id)) b.postDelayed(again, 450);
                } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                    b.removeCallbacks(again);
                    // A quick tap keeps a modifier on until the next tap. Holding it works like a real key.
                    boolean quick = a == MotionEvent.ACTION_UP && SystemClock.uptimeMillis() - at < HOLD_MS;
                    if (hold && quick && !latched.containsKey(id)) { latched.put(id, b); return true; }
                    latched.remove(id);
                    press(id, false);
                    b.look(false);
                }
                return true;
            }
        });
        return b;
    }

    /** Drag the handle (or the folded tab) and let go near an edge: the strip moves there. A tap on the tab opens it. */
    private OnTouchListener mover(Runnable tap) {
        return new OnTouchListener() {
            float sx, sy;
            boolean moving;

            @SuppressLint("ClickableViewAccessibility")
            @Override public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        sx = e.getRawX();
                        sy = e.getRawY();
                        moving = false;
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        if (!moving && Math.hypot(e.getRawX() - sx, e.getRawY() - sy) < ui.px(8)) return true;
                        moving = true;
                        setTranslationX(e.getRawX() - sx);
                        setTranslationY(e.getRawY() - sy);
                        setElevation(ui.px(16));
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        setTranslationX(0);
                        setTranslationY(0);
                        setElevation(ui.px(8));
                        // A cancelled touch goes nowhere. Rebuilding the strip now would cancel this very touch again.
                        if (e.getActionMasked() != MotionEvent.ACTION_UP) return true;
                        if (!moving) { if (tap != null) post(tap); return true; }
                        View all = (View) getParent();
                        int[] o = new int[2];
                        all.getLocationOnScreen(o);
                        float x = e.getRawX() - o[0], y = e.getRawY() - o[1];
                        float[] near = {x, all.getWidth() - x, y, all.getHeight() - y};
                        int best = 0;
                        for (int i = 1; i < 4; i++) if (near[i] < near[best]) best = i;
                        String to = EDGES[best];
                        post(() -> setEdge(to));
                        return true;
                    default:
                        return true;
                }
            }
        };
    }

    void release() {
        for (Map.Entry<String, Cell> e : latched.entrySet()) { press(e.getKey(), false); e.getValue().look(false); }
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
