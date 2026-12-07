package app.pixelshade;

import android.accessibilityservice.AccessibilityService;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.util.Log;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import rikka.shizuku.Shizuku;

/** Hosts the shade windows and watches the navigation buttons to close it at the right time. */
public class ShadeService extends AccessibilityService {
    static ShadeService instance;
    Shade shade;

    private final Shizuku.OnBinderReceivedListener onShizuku = this::applyBlock;

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("shade", Context.MODE_PRIVATE);
    }

    @Override
    protected void onServiceConnected() {
        instance = this;
        Ui.init(this);
        shade = new Shade(this);
        shade.start();
        try {
            Shizuku.addBinderReceivedListenerSticky(onShizuku);
        } catch (Throwable t) {
            Log.w(Shell.TAG, "shizuku listener", t);
        }
    }

    /** Blocks the ColorOS shade while this service runs, if the user turned that on. */
    void applyBlock() {
        boolean block = prefs(this).getBoolean("block", false);
        Shell.background(() -> {
            if (Shell.ready()) {
                Shell.grantAll(getPackageName());
                Shell.blockSystemShade(block);
            }
        });
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent e) {
        if (shade == null) {
            return;
        }
        int type = e.getEventType();
        CharSequence pkg = e.getPackageName();
        if (type == AccessibilityEvent.TYPE_VIEW_CLICKED && pkg != null && "com.android.systemui".contentEquals(pkg)) {
            AccessibilityNodeInfo src = e.getSource();
            String id = src != null ? src.getViewIdResourceName() : null;
            if (id != null && (id.endsWith(":id/home") || id.endsWith(":id/recent_apps"))) {
                shade.closeNow();
            }
        } else if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            shade.updateStrip();
        }
    }

    @Override
    public void onInterrupt() {
    }

    @Override
    public boolean onUnbind(Intent intent) {
        teardown();
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        teardown();
        super.onDestroy();
    }

    private void teardown() {
        try {
            Shizuku.removeBinderReceivedListener(onShizuku);
        } catch (Throwable ignored) {
        }
        Shell.background(() -> Shell.blockSystemShade(false));
        if (shade != null) {
            shade.destroy();
            shade = null;
        }
        instance = null;
    }
}
