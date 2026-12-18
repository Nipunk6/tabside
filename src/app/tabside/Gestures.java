package app.tabside;

import java.util.ArrayDeque;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Turns fingers, the pen and a mouse into commands for the Mac, modelled on a Mac with a touch screen.
 * The same rules as web/touch.js. Positions come in as dp; they go out as 0..1 fractions of the picture.
 *
 * One finger: tap clicks. Drag scrolls, with momentum, unless it starts on something made for dragging
 * (the Mac is asked what is there). Touch and hold, then move: drag anything. Hold still: right click.
 * Two fingers: scroll, pinch, tap for right click; from the right edge Notification Centre, from the left edge a page back.
 * Three or four: switch spaces, Mission Control, app windows. Four or five: pinch for Apps, spread for the desktop.
 * As a trackpad, one finger moves the pointer instead, which suits small screens.
 */
final class Gestures {
    interface Host {
        void send(Map<String, Object> m);
        Object later(Runnable r, long ms);
        void cancel(Object token);
        /** Runs r with the time in milliseconds at the next screen refresh. */
        void frame(Frame r);
        void spot(float x, float y, int state);         // 0 gone, 1 touching, 2 held
        void pen(float x, float y, int state);          // 0 gone, 1 near, 2 touching
        /** The tablet itself grabbed a swipe with this many fingers. */
        void stolen(int fingers);
        /** The pen's button switched the eraser or panning on or off for the strokes to come. */
        void penMode(int what, boolean on);
        /** The pointer moved, as a fraction of the picture. Only when used as a trackpad. */
        void pointer(double x, double y);
    }
    interface Frame { void at(double ms); }

    static final int RIGHT_CLICK = 0, ERASE = 1, PAN = 2;

    private static final float SLOP = 9, DOUBLE_PX = 36, PINCH = 14, SWIPE = 22, EDGE = 36, GRAB = 0.18f;
    private static final int HOLD = 380, MENU = 900, DOUBLE = 400;
    private static final double DECAY = 0.002;

    private static final class P { float x, y; P(float x, float y) { this.x = x; this.y = y; } }
    private static final class Trail { final float x, y; final double at; Trail(float x, float y, double at) { this.x = x; this.y = y; this.at = at; } }

    private final Host host;
    float left, top, width = 1, height = 1;             // where the picture is
    float screen;                                       // how wide the screen is
    boolean mouseMode;                                  // one finger always drags
    boolean pad;                                        // one finger moves the pointer, as on a trackpad
    boolean many = true;                                // three fingers and more are for the Mac, not the tablet
    int penButton = RIGHT_CLICK;
    float lastY = 0.5f;                                 // last touched height, 0..1

    private final Map<Integer, P> fingers = new LinkedHashMap<>();
    private String state = "idle";
    private float startX, startY;
    private double startAt;
    private double tapAt = -1e9;
    private float tapX, tapY;
    private int tapN, id, dragN;
    private Boolean handle;
    private Object hold;
    private float twoX, twoY, twoD, zoomFrom, zoomTo;
    private P three;
    private float threeSize;
    private int edge;
    private double spotX = 0.5, spotY = 0.5, padAt;
    private P padFrom;
    private boolean zoomQueued;

    Gestures(Host h) { host = h; }

    private double frac(double v) { return Math.round(Math.min(1, Math.max(0, v)) * 1e5) / 1e5; }
    private double fx(float x) { return frac((x - left) / width); }
    private double fy(float y) { return frac((y - top) / height); }
    private void send(Object... kv) { host.send(Json.of(kv)); }

    /** Adds where a finger acts: under it, or wherever the pointer is when used as a trackpad. */
    private Map<String, Object> act(float x, float y, Object... kv) {
        Map<String, Object> m = Json.of(kv);
        m.put("x", pad ? spotX : fx(x));
        m.put("y", pad ? spotY : fy(y));
        if (pad) m.put("ms", 1);
        return m;
    }

    double spotX() { return spotX; }
    double spotY() { return spotY; }

    private void movePad(P p, double at) {
        float dx = p.x - padFrom.x, dy = p.y - padFrom.y;
        double gain = 1 + Math.min(2.5, dist(dx, dy) / Math.max(1, at - padAt) * 1.4);       // slow is exact, fast goes far
        padFrom = new P(p.x, p.y);
        padAt = at;
        spotX = frac(spotX + dx * gain / width);
        spotY = frac(spotY + dy * gain / height);
        lastY = (float) spotY;
        host.pointer(spotX, spotY);
    }
    private static double dist(double x, double y) { return Math.hypot(x, y); }

    // ---------- moves: at most one per screen refresh ----------

    private Map<String, Object> queued;
    private boolean moveWaiting;

    private void later(Object... kv) {
        queued = Json.of(kv);
        if (moveWaiting) return;
        moveWaiting = true;
        host.frame(t -> { moveWaiting = false; flush(); });
    }

    private void flush() {
        if (queued != null) host.send(queued);
        queued = null;
    }

    private void countTap(float x, float y, double at) {
        boolean again = at - tapAt < DOUBLE && dist(x - tapX, y - tapY) < DOUBLE_PX;
        tapN = again ? Math.min(3, tapN + 1) : 1;
        tapAt = at;
        if (!again) { tapX = x; tapY = y; }
    }

    // ---------- fingers ----------

    void down(int pointer, float x, float y, double at, float size) {
        if (isPalm(at, size)) {
            palms++;
            palmWhy = penDown ? "pen touching" : at - penAt < 800 ? "pen near" : "large touch " + Math.round(size);
            return;
        }
        fingers.put(pointer, new P(x, y));
        int n = fingers.size();
        if (n == 1) begin(x, y, at);
        else if (n == 2 && (state.equals("pending") || state.equals("caught") || state.equals("scroll") || state.equals("pad"))) beginTwo();
        else if (n > 3 && state.equals("three") && three != null) { three = middle(); threeSize = size(three); }
        else if (n == 3 && state.startsWith("two") && (state.equals("two") || at - startAt < 250)) beginThree();
    }

    /** Updates one finger; call moved() once all of them are in. */
    void track(int pointer, float x, float y) {
        P p = fingers.get(pointer);
        if (p != null) { p.x = x; p.y = y; }
    }

    void moved(double at) {
        if (fingers.isEmpty()) return;
        if (state.equals("three")) moveThree();
        else if (state.startsWith("two")) moveTwo(at);
        else moveOne(fingers.values().iterator().next(), at);
    }

    void up(int pointer, float x, float y, double at, boolean cancelled) {
        if (fingers.remove(pointer) == null || !fingers.isEmpty()) return;
        host.cancel(hold);
        host.spot(0, 0, 0);
        String s = state;
        state = "idle";
        if (s.equals("drag")) { flush(); host.send(act(x, y, "t", "u", "b", 0, "n", dragN)); }
        else if (s.equals("scroll") || s.equals("two-scroll")) glide(at, cancelled);
        else if (s.equals("two-pinch")) send("t", "z", "p", "e", "k", 0);
        else if (cancelled) return;
        else if (s.equals("pending")) {
            countTap(startX, startY, at);
            host.send(act(tapX, tapY, "t", "c", "b", 0, "n", tapN, "i", id));
        } else if (s.equals("armed")) { menu(); state = "idle"; }
        else if (s.equals("two") && at - startAt < 400) host.send(act(twoX, twoY, "t", "c", "b", 1, "n", 1));
    }

    private void begin(float x, float y, double at) {
        boolean caught = gliding;                       // touching a moving page stops it, and is not a click
        stopGlide();
        startX = x; startY = y; startAt = at;
        lastY = (float) fy(y);
        nearX = fx(x); nearY = fy(y);
        state = caught ? "caught" : "pending";
        handle = null;
        host.cancel(hold);
        padFrom = new P(x, y);
        padAt = at;
        if (caught) return;
        if (!pad) {
            host.spot(x, y, 1);
            send("t", "p", "x", fx(x), "y", fy(y), "i", ++id);
        }
        hold = host.later(() -> {
            if (!state.equals("pending")) return;
            state = "armed";
            if (!pad) host.spot(startX, startY, 2);
            hold = host.later(() -> { if (state.equals("armed")) menu(); }, MENU - HOLD);
        }, HOLD);
    }

    private void menu() {
        state = "spent";
        host.spot(0, 0, 0);
        host.send(act(startX, startY, "t", "c", "b", 1, "n", 1, "i", id));
    }

    /** The Mac's answer: is this spot made for dragging? */
    void hit(int touch, boolean drags) {
        if (touch != id) return;
        handle = drags;
        // It can lose the race against a quick finger; change over if the scroll has only just begun.
        if (drags && state.equals("scroll") && !mouseMode && System.nanoTime() / 1e6 - scrollBegan < 150) { endScroll(); beginDrag(); }
    }

    private boolean again() { return startAt - tapAt < DOUBLE && dist(startX - tapX, startY - tapY) < DOUBLE_PX; }

    private void beginDrag() {
        state = "drag";
        dragN = again() && !pad ? Math.min(3, tapN + 1) : 1;
        host.spot(0, 0, 0);
        host.send(act(startX, startY, "t", "d", "b", 0, "n", dragN));
    }

    private void moveOne(P p, double at) {
        float dx = p.x - startX, dy = p.y - startY;
        if (dist(dx, dy) > SLOP && (state.equals("pending") || state.equals("armed") || state.equals("caught"))) {
            host.cancel(hold);
            if (pad && !state.equals("armed") && !again()) state = "pad";
            else if (state.equals("armed") || (state.equals("pending") && (mouseMode || Boolean.TRUE.equals(handle) || again()))) beginDrag();
            else {
                state = "scroll";
                host.spot(0, 0, 0);
                lock = Math.abs(dy) > 2 * Math.abs(dx) ? 'y' : Math.abs(dx) > 2 * Math.abs(dy) ? 'x' : 0;
                beginScroll(startX, startY, p.x, p.y, at);
            }
        }
        if (pad && (state.equals("pad") || state.equals("drag"))) { movePad(p, at); later("t", state.equals("pad") ? "m" : "g", "ms", 1, "x", spotX, "y", spotY, "b", 0); return; }
        if (state.equals("drag")) later("t", "g", "x", fx(p.x), "y", fy(p.y), "b", 0);
        else if (state.equals("scroll")) scrollTo(p.x, p.y, at);
    }

    private float[] spread() {
        P a = null, b = null;
        for (P p : fingers.values()) { if (a == null) a = p; else if (b == null) b = p; }
        return new float[] {(a.x + b.x) / 2, (a.y + b.y) / 2, (float) dist(a.x - b.x, a.y - b.y)};
    }

    private void beginTwo() {
        host.cancel(hold);
        host.spot(0, 0, 0);
        if (state.equals("scroll")) endScroll();
        float[] c = spread();
        twoX = c[0]; twoY = c[1]; twoD = c[2];
        state = "two";
        float low = Float.MAX_VALUE, high = 0, all = screen > 0 ? screen : 2 * left + width;
        for (P p : fingers.values()) { low = Math.min(low, p.x); high = Math.max(high, p.x); }
        edge = high > all - EDGE && low > all - 220 ? -1 : low < EDGE && high < 220 ? 1 : 0;
    }

    private void moveTwo(double at) {
        if (fingers.size() < 2) return;
        float[] c = spread();
        if (state.equals("two")) {
            float in = (c[0] - twoX) * edge;
            if (edge != 0 && in > 4 && in > 1.5 * Math.abs(c[1] - twoY)) {
                if (in > 30) { state = "three"; three = null; send("t", "w", "d", edge < 0 ? "notes" : "back"); }
                return;
            }
            double moved = dist(c[0] - twoX, c[1] - twoY), pinched = Math.abs(c[2] - twoD);
            if (pinched > PINCH && pinched > moved * 1.3) {
                state = "two-pinch";
                zoomFrom = c[2];
                host.send(act(twoX, twoY, "t", "m"));
                send("t", "z", "p", "b", "k", 0);
            } else if (moved > SLOP) {
                state = "two-scroll";
                lock = 0;
                beginScroll(twoX, twoY, c[0], c[1], at);
            } else return;
        }
        if (state.equals("two-scroll")) { scrollTo(c[0], c[1], at); return; }
        zoomTo = c[2];
        if (zoomQueued) return;
        zoomQueued = true;
        host.frame(t -> {
            zoomQueued = false;
            if (!state.equals("two-pinch") || zoomFrom < 1) return;
            send("t", "z", "p", "c", "k", Math.round((zoomTo / zoomFrom - 1) * 1e4) / 1e4);
            zoomFrom = zoomTo;
        });
    }

    private P middle() {
        float x = 0, y = 0;
        for (P p : fingers.values()) { x += p.x; y += p.y; }
        return new P(x / fingers.size(), y / fingers.size());
    }

    private void beginThree() {
        if (state.equals("two-scroll")) endScroll();
        if (state.equals("two-pinch")) send("t", "z", "p", "e", "k", 0);
        state = "three";
        three = many ? middle() : null;
        threeSize = many ? size(three) : 0;
    }

    /** How far the fingers are from their middle. */
    private float size(P m) {
        float s = 0;
        for (P p : fingers.values()) s += dist(p.x - m.x, p.y - m.y);
        return s / fingers.size();
    }

    private void moveThree() {
        if (three == null || fingers.size() < 3) return;
        P m = middle();
        float far = Math.max(Math.abs(m.x - three.x), Math.abs(m.y - three.y)), grown = size(m) - threeSize;
        // Four or five fingers closing or opening. Judged first, as the middle of a pinching hand drifts too.
        boolean grab = fingers.size() > 3 && Math.abs(grown) > far * 0.7;
        if (grab && Math.abs(grown) > Math.max(16, GRAB * threeSize)) { three = null; send("t", "w", "d", grown < 0 ? "apps" : "desktop"); return; }
        if (far >= SWIPE && !grab) swipe(m);
    }

    private void swipe(P m) {
        float dx = m.x - three.x, dy = m.y - three.y;
        three = null;                                   // once per gesture
        send("t", "w", "d", Math.abs(dx) > Math.abs(dy) ? (dx < 0 ? "left" : "right") : dy < 0 ? "up" : "down");
    }

    /**
     * Android took the touches away. Tablets do that when they claim a swipe for themselves, such as a three-finger
     * screenshot. The fingers had usually started moving by then, which is enough to know what was meant for the Mac.
     */
    void taken() {
        int n = fingers.size();
        if (many && n >= 3 && (state.equals("three") || state.startsWith("two"))) {
            if (state.equals("three") && three != null) {
                P m = middle();
                if (Math.max(Math.abs(m.x - three.x), Math.abs(m.y - three.y)) > 4) swipe(m);
            }
            host.stolen(n);
        }
        drop();
    }

    // ---------- scrolling ----------

    private final ArrayDeque<Trail> trail = new ArrayDeque<>();
    private char lock;
    private boolean scrolling, gliding, pouring;
    private double scrollBegan, sumX, sumY;
    private String sumPhase;
    private int glideRun;

    private void beginScroll(float x, float y, float nowX, float nowY, double at) {
        scrollBegan = System.nanoTime() / 1e6;
        trail.clear();
        trail.add(new Trail(nowX, nowY, at));           // start from here, so the page does not jump
        host.send(act(x, y, "t", "m"));
        send("t", "s", "p", "b", "dx", 0, "dy", 0);
        scrolling = true;
    }

    private void scrollTo(float x, float y, double at) {
        Trail p = trail.getLast();
        push(x - p.x, y - p.y, "c");
        trail.add(new Trail(x, y, at));
        while (trail.size() > 2 && at - trail.getFirst().at > 80) trail.removeFirst();
    }

    private void push(double dx, double dy, String phase) {
        if (lock != 'y') sumX += dx / width;
        if (lock != 'x') sumY += dy / height;
        sumPhase = phase;
        if (pouring) return;
        pouring = true;
        host.frame(t -> { pouring = false; pour(); });
    }

    private void pour() {
        if (sumPhase != null && (sumX != 0 || sumY != 0)) send("t", "s", "p", sumPhase, "dx", sumX, "dy", sumY);
        sumX = sumY = 0;
        sumPhase = null;
    }

    private void endScroll() {
        if (!scrolling) return;
        scrolling = false;
        pour();
        send("t", "s", "p", "e", "dx", 0, "dy", 0);
    }

    private void glide(double now, boolean cancelled) {
        Trail a = trail.getFirst(), b = trail.getLast();
        double dt = b.at - a.at;
        endScroll();
        if (cancelled || now - b.at > 60 || dt < 8) return;     // the finger had stopped before lifting
        double x = lock == 'y' ? 0 : (b.x - a.x) / dt, y = lock == 'x' ? 0 : (b.y - a.y) / dt;
        if (dist(x, y) < 0.1) return;
        gliding = true;
        send("t", "s", "p", "B", "dx", 0, "dy", 0);
        glideStep(++glideRun, x, y, -1);
    }

    private void glideStep(int run, double x, double y, double then) {
        host.frame(t -> {
            if (run != glideRun || !gliding) return;
            double ms = then < 0 ? 8 : Math.min(50, Math.max(0, t - then)), k = Math.exp(-DECAY * ms), reach = (1 - k) / DECAY;
            push(x * reach, y * reach, "C");
            if (dist(x * k, y * k) < 0.02) stopGlide(); else glideStep(run, x * k, y * k, t);
        });
    }

    private void stopGlide() {
        if (!gliding) return;
        gliding = false;
        pour();
        send("t", "s", "p", "E", "dx", 0, "dy", 0);
    }

    /** Forget the fingers on the glass and let go of whatever they were doing. */
    void drop() {
        host.cancel(hold);
        host.spot(0, 0, 0);
        stopGlide();
        endScroll();
        if (state.equals("drag")) {
            flush();
            P p = fingers.isEmpty() ? new P(startX, startY) : fingers.values().iterator().next();
            host.send(act(p.x, p.y, "t", "u", "b", 0, "n", 1));
        }
        if (state.equals("two-pinch")) send("t", "z", "p", "e", "k", 0);
        fingers.clear();
        state = "idle";
    }

    // ---------- pen ----------

    private double penAt = -1e9, stirredAt = -1e9;
    int palms;                  // fingers taken for a resting hand, for the Mac's log
    String palmWhy = "";
    private float restX, restY;
    private boolean penNear, penDown, penErasing, penPanning;
    private int penB;
    private boolean buttonDown, buttonUsed, kept;        // kept: switched on by a press, until the next press
    private double nearX = 0.5, nearY = 0.5;            // last place touched or pointed at
    private Object penGone;

    /** While the pen is near, skin on the glass is a resting hand. Just after, only large contacts are. */
    private boolean isPalm(double at, float size) {
        double since = at - penAt;
        return penDown || (penNear && since < 800) || since < 400 || (since < 30000 && size > 70);
    }

    private void near(boolean eraser) {
        host.cancel(penGone);
        if (penNear && eraser == penErasing) return;
        penNear = true;
        penErasing = eraser;
        send("t", "h", "on", 1, "er", eraser ? 1 : 0);      // drawing apps want to hear that a pen is close
    }

    private void pen(String t, float x, float y, float pressure, float tx, float ty, boolean now) {
        Map<String, Object> m = Json.of("t", t, "x", fx(x), "y", fy(y), "pr", Math.round(pressure * 1000) / 1000.0, "tx", Math.round(tx * 1000) / 1000.0, "ty", Math.round(ty * 1000) / 1000.0);
        if (!t.equals("m")) { m.put("b", penB); m.put("n", tapN); }
        if (now) { flush(); host.send(m); return; }
        queued = m;
        if (moveWaiting) return;
        moveWaiting = true;
        host.frame(f -> { moveWaiting = false; flush(); });
    }

    /**
     * Held during a stroke, the button changes that stroke. Pressed by itself it right clicks where the pen is, or
     * switches the eraser or panning on until the next press: many pens only say "pressed" once the button is let go.
     */
    void pressButton(boolean down) {
        if (down == buttonDown) return;
        buttonDown = down;
        if (down) { buttonUsed = penDown; return; }
        if (buttonUsed) return;
        if (penButton == RIGHT_CLICK) { flush(); send("t", "c", "x", nearX, "y", nearY, "b", 1, "n", 1); }
        else { kept = !kept; host.penMode(penButton, kept); }
    }

    void setPenButton(int what) { penButton = what; kept = false; }

    void penHover(float x, float y, float tx, float ty, double at, boolean eraser) {
        // A pen lying on the glass reports itself for ever. Only a pen in a hand, never quite still, keeps fingers out.
        if (Math.abs(x - restX) > 3 || Math.abs(y - restY) > 3) { restX = x; restY = y; stirredAt = at; }
        if (at - stirredAt < 3000) penAt = at;
        nearX = fx(x); nearY = fy(y);
        near(eraser || (kept && penButton == ERASE));
        host.pen(x, y, 1);
        pen("m", x, y, 0, tx, ty, false);
    }

    void penDown(float x, float y, float pressure, float tx, float ty, double at, boolean eraser, boolean inEvent) {
        penAt = at;
        boolean button = inEvent || buttonDown || kept;
        buttonUsed = true;
        nearX = fx(x); nearY = fy(y);
        drop();                                         // a resting palm may have started something
        penB = button && penButton == RIGHT_CLICK ? 1 : 0;
        penPanning = button && penButton == PAN;
        near(eraser || (button && penButton == ERASE));
        countTap(x, y, at);
        penDown = true;
        lastY = (float) fy(y);
        host.pen(x, y, 2);
        if (penPanning) send("t", "k", "code", "Space", "down", true);
        pen("d", x, y, pressure, tx, ty, true);
    }

    void penMove(float x, float y, float pressure, float tx, float ty, double at) {
        if (!penDown) return;
        penAt = at;
        host.pen(x, y, 2);
        pen("g", x, y, pressure, tx, ty, true);
    }

    void penUp(float x, float y, float tx, float ty, double at) {
        penAt = at;
        nearX = fx(x); nearY = fy(y);
        if (penDown) pen("u", x, y, 0, tx, ty, true);
        if (penPanning) send("t", "k", "code", "Space", "down", false);
        penDown = penPanning = false;
        host.pen(x, y, 1);
        host.cancel(penGone);
        penGone = host.later(this::penAway, 800);       // tablets without hover never say it left
    }

    void penAway() {
        host.cancel(penGone);
        if (!penNear || penDown) return;
        penNear = false;
        flush();
        send("t", "h", "on", 0, "er", penErasing ? 1 : 0);
        host.pen(0, 0, 0);
    }

    // ---------- mouse ----------

    private int mouseB;

    void mouse(int action, float x, float y, double at, boolean right) {
        // 0 hover, 1 down, 2 drag, 3 up
        if (action == 0) later("t", "m", "ms", 1, "x", fx(x), "y", fy(y));
        else if (action == 1) {
            mouseB = right ? 1 : 0;
            countTap(x, y, at);
            flush();
            send("t", "d", "ms", 1, "x", fx(x), "y", fy(y), "b", mouseB, "n", tapN);
        } else if (action == 2) later("t", "g", "ms", 1, "x", fx(x), "y", fy(y), "b", mouseB);
        else { flush(); send("t", "u", "ms", 1, "x", fx(x), "y", fy(y), "b", mouseB, "n", tapN); }
    }

    void wheel(float dx, float dy) { send("t", "s", "ms", 1, "dx", dx / width, "dy", dy / height); }
}
