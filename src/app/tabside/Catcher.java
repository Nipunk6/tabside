package app.tabside;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.os.Build;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.accessibility.AccessibilityEvent;

/**
 * Takes every touch before the tablet's own gestures see it, and hands it to the app. Only while the Mac's picture is
 * in front: at all other times Android is told to leave touches alone, so a crash or a switch of apps gives them back.
 * Runs in the app's own process, on the same thread as its screen.
 *
 * Since Android 14 a service can simply ask for the raw events of the touch screen and the pen; they then go nowhere
 * else. The older way, touch exploration, is made for screen readers and changes what a single touch means.
 */
public final class Catcher extends AccessibilityService {
    static final int NEEDS = 34;        // Android 14
    static Catcher it;                  // running, because the person switched it on in Settings
    static Main front;

    private int taking;
    private boolean listening;

    static boolean canTouch() { return it != null && Build.VERSION.SDK_INT >= NEEDS; }

    @Override protected void onServiceConnected() { it = this; if (front != null) front.catcherChanged(true); }
    @Override public void onDestroy() {
        if (it == this) it = null;
        if (front != null) front.catcherChanged(false);
        super.onDestroy();
    }

    /**
     * Fingers and pen, the pen alone, or neither. With the pen alone, fingers go the usual way and the tablet's own
     * gestures keep working; a hovering pen then cannot hold fingers up on their way to the app either.
     * Returns whether anything changed.
     */
    synchronized boolean hold(boolean touches, boolean pen, boolean buttons) {
        int sources = touches ? InputDevice.SOURCE_TOUCHSCREEN | InputDevice.SOURCE_STYLUS : pen ? InputDevice.SOURCE_STYLUS : 0;
        if (sources == taking && buttons == listening) return false;
        AccessibilityServiceInfo info = getServiceInfo();
        if (info == null) return false;
        if (Build.VERSION.SDK_INT >= NEEDS) info.setMotionEventSources(sources);
        int keys = AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS;
        info.flags = buttons ? info.flags | keys : info.flags & ~keys;
        setServiceInfo(info);
        taking = sources;
        listening = buttons;
        return true;
    }

    /** Gives every touch and key back to the tablet at once. Safe from any thread: used when the app crashes or freezes. */
    static void letGo() {
        Catcher c = it;
        if (c == null) return;
        try { c.hold(false, false, false); } catch (Throwable ignored) { }
    }

    boolean taking() { return taking != 0 || listening; }

    @Override public void onMotionEvent(MotionEvent e) {
        if (front != null) { if (taking != 0) front.caught(e); }
        else letGo();           // nobody to hand them to: never keep touches from the tablet
    }
    @Override protected boolean onKeyEvent(KeyEvent e) { return front != null && front.penKey(e); }
    @Override public void onAccessibilityEvent(AccessibilityEvent e) { }
    @Override public void onInterrupt() { }
}
