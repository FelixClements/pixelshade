package app.pixelshade;

import android.app.Activity;
import android.app.KeyguardManager;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.util.Log;

/**
 * Asks for the fingerprint / PIN before a sensitive action from the lock screen, then runs it.
 * If the phone is already unlocked the action runs straight away.
 */
public class UnlockActivity extends Activity {
    private static Runnable pending;
    private static long pendingAt;
    /** A tap that waited longer than this for the unlock is dropped instead of surprising the user later. */
    private static final long MAX_WAIT_MS = 60_000;

    static boolean locked(Context c) {
        return c.getSystemService(KeyguardManager.class).isKeyguardLocked();
    }

    /** Runs {@code action} once the user has unlocked. Returns false if it ran right away. */
    static boolean runUnlocked(Context c, Runnable action) {
        if (!locked(c)) {
            action.run();
            return false;
        }
        pending = action;
        pendingAt = android.os.SystemClock.elapsedRealtime();
        c.startActivity(new Intent(c, UnlockActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION
                        | Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS));
        return true;
    }

    private boolean asked;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setShowWhenLocked(true);
        if (!getSystemService(KeyguardManager.class).isKeyguardLocked()) {
            done(true);
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (!hasFocus || asked || isFinishing()) {
            return;
        }
        asked = true;
        // Asking only once this screen has focus; ColorOS cancels the bouncer if asked earlier.
        getSystemService(KeyguardManager.class).requestDismissKeyguard(this, new KeyguardManager.KeyguardDismissCallback() {
            @Override
            public void onDismissSucceeded() {
                Log.i(Shell.TAG, "unlock ok");
                done(true);
            }

            @Override
            public void onDismissCancelled() {
                Log.i(Shell.TAG, "unlock cancelled");
                done(false);
            }

            @Override
            public void onDismissError() {
                Log.i(Shell.TAG, "unlock error");
                done(false);
            }
        });
    }

    private void done(boolean ok) {
        Runnable r = pending;
        pending = null;
        boolean fresh = android.os.SystemClock.elapsedRealtime() - pendingAt < MAX_WAIT_MS;
        if (ok && r != null && fresh) {
            try {
                r.run();
            } catch (Throwable t) {
                Log.w(Shell.TAG, "unlocked action failed", t);
            }
        }
        finish();
        overridePendingTransition(0, 0);
    }
}
