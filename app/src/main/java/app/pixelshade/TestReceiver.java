package app.pixelshade;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Posts the test notification when the adb shell asks; lets the lock-screen flow be tested without unlocking. */
public class TestReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent i) {
        MainActivity.postTest(c);
    }
}
