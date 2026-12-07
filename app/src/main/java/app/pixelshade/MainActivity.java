package app.pixelshade;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.provider.Settings;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import rikka.shizuku.Shizuku;

/** Setup screen: shows what is ready and lets you turn the ColorOS shade block on or off. */
public class MainActivity extends Activity {
    private TextView info;
    private Switch block;
    private Switch pinMedia;
    private Switch mediaLock;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        super.onCreate(savedInstanceState);
        Ui.init(this);
        int pad = Ui.dp(24);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad * 3, pad, pad);

        TextView title = new TextView(this);
        title.setText("Pixel Shade");
        title.setTextSize(28);
        root.addView(title);

        info = new TextView(this);
        info.setTextSize(16);
        info.setPadding(0, pad, 0, pad);
        root.addView(info);

        block = new Switch(this);
        block.setText("Replace the ColorOS shade");
        block.setTextSize(16);
        block.setOnCheckedChangeListener((b, on) -> {
            ShadeService.prefs(this).edit().putBoolean("block", on).apply();
            ShadeService s = ShadeService.instance;
            if (s != null) {
                s.applyBlock();
            } else if (!on) {
                Shell.background(() -> Shell.blockSystemShade(false));
            }
        });
        root.addView(block);

        pinMedia = new Switch(this);
        pinMedia.setText("Pin media player");
        pinMedia.setTextSize(16);
        pinMedia.setPadding(0, Ui.dp(10), 0, 0);
        pinMedia.setOnCheckedChangeListener((b, on) -> ShadeService.prefs(this).edit().putBoolean("pin_media", on).apply());
        root.addView(pinMedia);

        mediaLock = new Switch(this);
        mediaLock.setText("Show media on lock screen");
        mediaLock.setTextSize(16);
        mediaLock.setPadding(0, Ui.dp(10), 0, Ui.dp(12));
        mediaLock.setOnCheckedChangeListener((b, on) -> ShadeService.prefs(this).edit().putBoolean("media_lockscreen", on).apply());
        root.addView(mediaLock);

        Button shizuku = new Button(this);
        shizuku.setText("Grant Shizuku access");
        shizuku.setOnClickListener(v -> {
            try {
                Shizuku.requestPermission(1);
            } catch (Throwable ignored) {
            }
        });
        root.addView(shizuku);

        Button setup = new Button(this);
        setup.setText("Finish setup with Shizuku");
        setup.setOnClickListener(v -> Shell.background(() -> {
            if (Shell.ready()) {
                String me = getPackageName() + "/" + ShadeService.class.getName();
                String cur = Shell.exec("settings get secure enabled_accessibility_services");
                cur = cur == null ? "" : cur.trim();
                if (!cur.contains(me)) {
                    String next = cur.isEmpty() || cur.equals("null") ? me : cur + ":" + me;
                    Shell.exec("settings put secure enabled_accessibility_services '" + next + "'");
                }
                Shell.grantAll(getPackageName());
            }
            runOnUiThread(this::refresh);
            // The services bind a moment after the settings change; refresh again once they have.
            info.postDelayed(this::refresh, 1500);
        }));
        root.addView(setup);

        Button test = new Button(this);
        test.setText("Open the shade now");
        test.setOnClickListener(v -> {
            ShadeService s = ShadeService.instance;
            if (s != null && s.shade != null) {
                s.shade.openFully(false);
            }
        });
        root.addView(test);

        Button edit = new Button(this);
        edit.setText("Edit tiles");
        edit.setOnClickListener(v -> startActivity(new Intent(this, EditTilesActivity.class)));
        root.addView(edit);

        Button notify = new Button(this);
        notify.setText("Send a test notification");
        notify.setOnClickListener(v -> postTest());
        root.addView(notify);

        ScrollView sv = new ScrollView(this);
        sv.addView(root);
        setContentView(sv);
        boolean night = (getResources().getConfiguration().uiMode
                & android.content.res.Configuration.UI_MODE_NIGHT_MASK) == android.content.res.Configuration.UI_MODE_NIGHT_YES;
        if (!night) {
            int light = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                    | android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
            getWindow().getInsetsController().setSystemBarsAppearance(light, light);
        }
        Shizuku.addRequestPermissionResultListener((c, r) -> runOnUiThread(this::refresh));
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
    }

    private void refresh() {
        boolean running;
        boolean granted = false;
        try {
            running = Shizuku.pingBinder();
            granted = running && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) {
            running = false;
        }
        String enabled = Settings.Secure.getString(getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        String me = new ComponentName(this, ShadeService.class).flattenToString();
        boolean service = enabled != null && enabled.contains(me);
        boolean notif = getSystemService(android.app.NotificationManager.class)
                .isNotificationListenerAccessGranted(new ComponentName(this, NotifService.class));
        info.setText("Shizuku running: " + yes(running)
                + "\nShizuku access: " + yes(granted)
                + "\nShade service: " + yes(service)
                + "\nNotification access: " + yes(notif)
                + "\n\nPull down from the top of the screen to open the shade. Pull down again for all Quick Settings."
                + " On the lock screen, anything private asks for your fingerprint or PIN first."
                + "\n\nIf this app stops or is turned off, the normal ColorOS shade comes back by itself.");
        block.setOnCheckedChangeListener(null);
        block.setChecked(ShadeService.prefs(this).getBoolean("block", false));
        block.setOnCheckedChangeListener((b, on) -> {
            ShadeService.prefs(this).edit().putBoolean("block", on).apply();
            ShadeService s = ShadeService.instance;
            if (s != null) {
                s.applyBlock();
            } else if (!on) {
                Shell.background(() -> Shell.blockSystemShade(false));
            }
        });

        pinMedia.setOnCheckedChangeListener(null);
        pinMedia.setChecked(ShadeService.prefs(this).getBoolean("pin_media", false));
        pinMedia.setOnCheckedChangeListener((b, on) -> ShadeService.prefs(this).edit().putBoolean("pin_media", on).apply());

        mediaLock.setOnCheckedChangeListener(null);
        mediaLock.setChecked(ShadeService.prefs(this).getBoolean("media_lockscreen", true));
        mediaLock.setOnCheckedChangeListener((b, on) -> ShadeService.prefs(this).edit().putBoolean("media_lockscreen", on).apply());
    }

    private void postTest() {
        postTest(this);
    }

    static void postTest(android.content.Context c) {
        android.app.NotificationManager nm = c.getSystemService(android.app.NotificationManager.class);
        nm.createNotificationChannel(new android.app.NotificationChannel("test", "Test",
                android.app.NotificationManager.IMPORTANCE_DEFAULT));
        android.app.PendingIntent pi = android.app.PendingIntent.getActivity(c, 0,
                new Intent(c, MainActivity.class), android.app.PendingIntent.FLAG_IMMUTABLE);
        nm.notify((int) (System.currentTimeMillis() % 100000), new android.app.Notification.Builder(c, "test")
                .setSmallIcon(R.drawable.ic_bell)
                .setContentTitle("Pixel Shade test")
                .setContentText("Tap me: this should open the Pixel Shade app.")
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build());
    }

    private static String yes(boolean b) {
        return b ? "yes" : "no";
    }
}
