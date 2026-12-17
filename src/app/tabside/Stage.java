package app.tabside;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;
import java.util.Collections;

/** Covers the picture: takes every touch, pen stroke and mouse move, and draws instant feedback. */
@SuppressLint("ViewConstructor")
final class Stage extends View {
    private final Gestures g;
    private final float dp;
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), ring = new Paint(Paint.ANTI_ALIAS_FLAG);
    private float spotX, spotY, penX, penY;
    private int spot, pen;
    private boolean penIsDown;

    Stage(Context c, Gestures g) {
        super(c);
        this.g = g;
        dp = c.getResources().getDisplayMetrics().density;
        ring.setStyle(Paint.Style.STROKE);
    }

    // Feedback drawn here is on screen at once, before the Mac's picture can answer.
    void spot(float x, float y, int state) { if (state != 0) { spotX = x * dp; spotY = y * dp; } spot = state; invalidate(); }
    void pen(float x, float y, int state) { if (state != 0) { penX = x * dp; penY = y * dp; } pen = state; invalidate(); }

    @Override protected void onDraw(Canvas c) {
        if (spot != 0) {
            float r = (spot == 2 ? 38 : 26) * dp;
            fill.setColor(0x38FFFFFF);
            ring.setColor(0x90FFFFFF);
            ring.setStrokeWidth(1.5f * dp);
            c.drawCircle(spotX, spotY, r, fill);
            c.drawCircle(spotX, spotY, r, ring);
        }
        if (pen != 0) {
            fill.setColor(pen == 2 ? 0x59FFFFFF : 0xFFFFFFFF);
            ring.setColor(0xB0000000);
            ring.setStrokeWidth(dp);
            c.drawCircle(penX, penY, 3.5f * dp, fill);
            c.drawCircle(penX, penY, 4f * dp, ring);
        }
    }

    /** Asks Android to leave swipes from the edges to us, such as going back. */
    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
        super.onLayout(changed, l, t, r, b);
        setSystemGestureExclusionRects(edges ? Collections.singletonList(new Rect(0, 0, r - l, b - t)) : Collections.emptyList());
    }

    private boolean edges = true;
    void keepEdges(boolean on) { edges = on; requestLayout(); }

    private static boolean isPen(int tool) { return tool == MotionEvent.TOOL_TYPE_STYLUS || tool == MotionEvent.TOOL_TYPE_ERASER; }

    private static boolean button(MotionEvent e) {
        return (e.getButtonState() & (MotionEvent.BUTTON_STYLUS_PRIMARY | MotionEvent.BUTTON_STYLUS_SECONDARY | MotionEvent.BUTTON_SECONDARY)) != 0;
    }

    private boolean pressed;

    private void sync(MotionEvent e) {
        boolean now = button(e);
        if (now != pressed) { pressed = now; g.pressButton(now); }
    }

    // Android gives how far the pen leans and in which direction; Mac apps want left-right and up-down, -1 to 1.
    private static float tiltX(float tilt, float turn) { return (float) (Math.atan2(Math.sin(-turn) * Math.sin(tilt), Math.cos(tilt)) / (Math.PI / 2)); }
    private static float tiltY(float tilt, float turn) { return (float) (Math.atan2(Math.cos(-turn) * Math.sin(tilt), Math.cos(tilt)) / (Math.PI / 2)); }

    @SuppressLint("ClickableViewAccessibility")
    @Override public boolean onTouchEvent(MotionEvent e) {
        int action = e.getActionMasked(), i = e.getActionIndex(), tool = e.getToolType(i);
        double t = e.getEventTime();
        if (action == MotionEvent.ACTION_CANCEL) {
            if (penIsDown) { penIsDown = false; g.penUp(penX / dp, penY / dp, 0, 0, t); }
            g.taken();
            return true;
        }
        if (tool == MotionEvent.TOOL_TYPE_MOUSE) {
            g.mouse(action == MotionEvent.ACTION_DOWN ? 1 : action == MotionEvent.ACTION_UP ? 3 : 2, e.getX() / dp, e.getY() / dp, t, button(e));
            return true;
        }
        switch (action) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_POINTER_DOWN:
                if (isPen(tool)) {
                    sync(e);
                    requestUnbufferedDispatch(e);       // every sample as it comes, not once per screen refresh
                    penIsDown = true;
                    float lean = e.getAxisValue(MotionEvent.AXIS_TILT, i), turn = e.getOrientation(i);
                    g.penDown(e.getX(i) / dp, e.getY(i) / dp, Math.min(1, e.getPressure(i)), tiltX(lean, turn), tiltY(lean, turn), t, tool == MotionEvent.TOOL_TYPE_ERASER, button(e));
                } else g.down(e.getPointerId(i), e.getX(i) / dp, e.getY(i) / dp, t, e.getTouchMajor(i) / dp);
                break;
            case MotionEvent.ACTION_MOVE:
                boolean fingers = false;
                for (int p = 0; p < e.getPointerCount(); p++) {
                    if (!isPen(e.getToolType(p))) { g.track(e.getPointerId(p), e.getX(p) / dp, e.getY(p) / dp); fingers = true; continue; }
                    for (int h = 0; h < e.getHistorySize(); h++) {
                        float lean = e.getHistoricalAxisValue(MotionEvent.AXIS_TILT, p, h), turn = e.getHistoricalOrientation(p, h);
                        g.penMove(e.getHistoricalX(p, h) / dp, e.getHistoricalY(p, h) / dp, Math.min(1, e.getHistoricalPressure(p, h)), tiltX(lean, turn), tiltY(lean, turn), e.getHistoricalEventTime(h));
                    }
                    float lean = e.getAxisValue(MotionEvent.AXIS_TILT, p), turn = e.getOrientation(p);
                    g.penMove(e.getX(p) / dp, e.getY(p) / dp, Math.min(1, e.getPressure(p)), tiltX(lean, turn), tiltY(lean, turn), t);
                }
                if (fingers) g.moved(t);
                break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_POINTER_UP:
                if (isPen(tool)) {
                    penIsDown = false;
                    float lean = e.getAxisValue(MotionEvent.AXIS_TILT, i), turn = e.getOrientation(i);
                    g.penUp(e.getX(i) / dp, e.getY(i) / dp, tiltX(lean, turn), tiltY(lean, turn), t);
                } else {
                    // Android may decide afterwards that a touch was a resting palm.
                    boolean taken = (e.getFlags() & 0x20) != 0;         // MotionEvent.FLAG_CANCELED, Android 13 and later
                    g.up(e.getPointerId(i), e.getX(i) / dp, e.getY(i) / dp, t, taken);
                }
                break;
            default:
        }
        return true;
    }

    @Override public boolean onHoverEvent(MotionEvent e) {
        int tool = e.getToolType(0), action = e.getActionMasked();
        if (isPen(tool)) {
            if (!penIsDown) sync(e);
            float lean = e.getAxisValue(MotionEvent.AXIS_TILT), turn = e.getOrientation();
            // Touching down also ends a hover; penAway ignores it then, as it waits for the pen to lift.
            if (action == MotionEvent.ACTION_HOVER_EXIT) postDelayed(() -> { if (!penIsDown && pen == 1) g.penAway(); }, 120);
            else g.penHover(e.getX() / dp, e.getY() / dp, tiltX(lean, turn), tiltY(lean, turn), e.getEventTime(), tool == MotionEvent.TOOL_TYPE_ERASER);
            return true;
        }
        if (tool == MotionEvent.TOOL_TYPE_MOUSE) { g.mouse(0, e.getX() / dp, e.getY() / dp, e.getEventTime(), false); return true; }
        return super.onHoverEvent(e);
    }

    @Override public boolean onGenericMotionEvent(MotionEvent e) {
        int a = e.getActionMasked();
        if ((a == MotionEvent.ACTION_BUTTON_PRESS || a == MotionEvent.ACTION_BUTTON_RELEASE) && isPen(e.getToolType(0))) { sync(e); return true; }
        if (e.getActionMasked() == MotionEvent.ACTION_SCROLL && e.isFromSource(InputDevice.SOURCE_CLASS_POINTER)) {
            g.wheel(-e.getAxisValue(MotionEvent.AXIS_HSCROLL) * 48, e.getAxisValue(MotionEvent.AXIS_VSCROLL) * 48);
            return true;
        }
        return super.onGenericMotionEvent(e);
    }
}
