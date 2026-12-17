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

    private boolean taking, listening;

    static boolean canTouch() { return it != null && Build.VERSION.SDK_INT >= NEEDS; }

    @Override protected void onServiceConnected() { it = this; if (front != null) front.catcherChanged(true); }
    @Override public void onDestroy() {
        if (it == this) it = null;
        if (front != null) front.catcherChanged(false);
        super.onDestroy();
    }

    /** Returns whether anything changed. */
    boolean hold(boolean touches, boolean buttons) {
        if (touches == taking && buttons == listening) return false;
        AccessibilityServiceInfo info = getServiceInfo();
        if (info == null) return false;
        if (Build.VERSION.SDK_INT >= NEEDS) info.setMotionEventSources(touches ? InputDevice.SOURCE_TOUCHSCREEN | InputDevice.SOURCE_STYLUS : 0);
        int keys = AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS;
        info.flags = buttons ? info.flags | keys : info.flags & ~keys;
        setServiceInfo(info);
        taking = touches;
        listening = buttons;
        return true;
    }

    @Override public void onMotionEvent(MotionEvent e) { if (taking && front != null) front.caught(e); }
    @Override protected boolean onKeyEvent(KeyEvent e) { return front != null && front.penKey(e); }
    @Override public void onAccessibilityEvent(AccessibilityEvent e) { }
    @Override public void onInterrupt() { }
}
