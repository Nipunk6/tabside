package app.tabside;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.accessibilityservice.TouchInteractionController;
import android.os.Build;
import android.view.Display;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.accessibility.AccessibilityEvent;

/**
 * Takes every touch before the tablet's own gestures see it, and hands it to the app. Only while the Mac's picture is
 * in front: at all other times Android is told to leave touches alone, so a crash or a switch of apps gives them back.
 * Runs in the app's own process, on the same thread as its screen.
 */
public final class Catcher extends AccessibilityService {
    static Catcher it;          // running, because the person switched it on in Settings
    static Main front;

    private Object taker;       // a Taker while touches are ours

    static boolean canTouch() { return it != null && Build.VERSION.SDK_INT >= 33; }

    @Override protected void onServiceConnected() { it = this; if (front != null) front.catcherChanged(); }
    @Override public void onDestroy() {
        if (it == this) it = null;
        taker = null;
        if (front != null) front.catcherChanged();
        super.onDestroy();
    }

    void hold(boolean touches, boolean buttons) {
        AccessibilityServiceInfo info = getServiceInfo();
        if (info == null) return;
        boolean take = touches && Build.VERSION.SDK_INT >= 33;
        int ours = AccessibilityServiceInfo.FLAG_REQUEST_TOUCH_EXPLORATION_MODE | AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS;
        int flags = (info.flags & ~ours) | (take ? AccessibilityServiceInfo.FLAG_REQUEST_TOUCH_EXPLORATION_MODE : 0) | (buttons ? AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS : 0);
        if (take && taker == null) { Taker t = new Taker(); taker = t; getTouchInteractionController(Display.DEFAULT_DISPLAY).registerCallback(getMainExecutor(), t); }
        if (flags != info.flags) { info.flags = flags; setServiceInfo(info); }
        if (!take && taker != null) { getTouchInteractionController(Display.DEFAULT_DISPLAY).unregisterCallback((Taker) taker); taker = null; }
    }

    private static final class Taker implements TouchInteractionController.Callback {
        @Override public void onMotionEvent(MotionEvent e) { if (front != null) front.caught(e); }
        @Override public void onStateChanged(int state) { }
    }

    @Override protected boolean onKeyEvent(KeyEvent e) { return front != null && front.penKey(e); }
    @Override public void onAccessibilityEvent(AccessibilityEvent e) { }
    @Override public void onInterrupt() { }
}
