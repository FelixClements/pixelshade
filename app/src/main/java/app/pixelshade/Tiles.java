package app.pixelshade;

import android.app.NotificationManager;
import android.app.UiModeManager;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.location.LocationManager;
import android.media.AudioManager;
import android.net.ConnectivityManager;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.nfc.NfcAdapter;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.AlarmClock;
import android.provider.MediaStore;
import android.provider.Settings;
import android.telephony.TelephonyManager;
import android.text.TextUtils;
import android.util.Log;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** The Quick Settings tiles: which ones are shown, reading their state and switching them. */
final class Tiles {
    /** Every tile PixelShade knows, in the default order. */
    static final String[] ALL = {
            "wifi", "bt", "dnd", "torch", "rotate", "saver", "airplane", "dark",
            "location", "data", "hotspot", "nfc", "camera_access", "mic_access", "nightlight", "screenshot",
            "sound", "datasaver", "stayawake", "dim", "invert", "autobright", "qr", "camera",
            "lock", "alarm", "calc", "daltonizer", "sync", "adbwifi"};

    private static final String PREF_ORDER = "tiles";
    private static final String PREF_AWAKE_PREV = "awake_prev";
    /** Screen timeout used by "Stay awake": as long as Android allows. */
    private static final int AWAKE_TIMEOUT = Integer.MAX_VALUE;
    private static final ComponentName QR_SCANNER = new ComponentName("com.google.android.gms",
            "com.google.android.gms.mlkit.barcode.ui.PlatformBarcodeScanningActivityProxy");

    static final class Tile {
        final String id;
        String label;
        int icon;
        boolean on;
        String secondary;
        /** Needs the phone unlocked before it can be changed from the lock screen. */
        boolean sensitive;
        /** Shows a chevron; tapping it opens the matching settings page. */
        boolean detail;
        /** Does something once (opens an app, takes a screenshot) instead of switching on/off. */
        boolean action;

        Tile(String id) {
            this.id = id;
        }
    }

    private final Context c;
    final List<Tile> list = new ArrayList<>();
    private final CameraManager cam;
    private String torchId;
    private boolean torchOn;
    Runnable onChange;

    Tiles(Context c) {
        this.c = c;
        cam = c.getSystemService(CameraManager.class);
        try {
            for (String id : cam.getCameraIdList()) {
                Boolean flash = cam.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE);
                Integer facing = cam.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING);
                if (Boolean.TRUE.equals(flash) && facing != null && facing == CameraCharacteristics.LENS_FACING_BACK) {
                    torchId = id;
                    break;
                }
            }
            cam.registerTorchCallback(new CameraManager.TorchCallback() {
                @Override
                public void onTorchModeChanged(String cameraId, boolean enabled) {
                    if (cameraId.equals(torchId)) {
                        torchOn = enabled;
                        changed();
                    }
                }
            }, new Handler(Looper.getMainLooper()));
        } catch (Throwable t) {
            Log.w(Shell.TAG, "torch setup failed", t);
        }
        reload();
    }

    private void changed() {
        if (onChange != null) {
            onChange.run();
        }
    }

    // ---- which tiles are shown -----------------------------------------------------------------

    /** The tiles the user chose to show, in their order. */
    static List<String> shown(Context c) {
        String saved = ShadeService.prefs(c).getString(PREF_ORDER, null);
        List<String> out = new ArrayList<>();
        List<String> known = Arrays.asList(ALL);
        if (saved == null) {
            out.addAll(known);
        } else if (!saved.isEmpty()) {
            for (String id : saved.split(",")) {
                if (known.contains(id) && !out.contains(id)) {
                    out.add(id);
                }
            }
        }
        out.removeIf(id -> !available(c, id));
        return out;
    }

    static void saveShown(Context c, List<String> ids) {
        ShadeService.prefs(c).edit().putString(PREF_ORDER, TextUtils.join(",", ids)).apply();
    }

    /** False for tiles this phone can't do (no NFC chip, no QR scanner installed...). */
    static boolean available(Context c, String id) {
        switch (id) {
            case "nfc":
                return NfcAdapter.getDefaultAdapter(c) != null;
            case "qr":
            case "camera":
            case "alarm":
            case "calc": {
                Intent i = launchIntent(id, false);
                return i != null && i.resolveActivity(c.getPackageManager()) != null;
            }
            default:
                return true;
        }
    }

    /** Re-reads which tiles are shown. Call before building the panel. */
    void reload() {
        list.clear();
        for (String id : shown(c)) {
            list.add(make(id));
        }
    }

    static Tile make(String id) {
        Tile t = new Tile(id);
        switch (id) {
            case "wifi": t.label = "Wi-Fi"; t.icon = R.drawable.ic_wifi; t.sensitive = true; t.detail = true; break;
            case "bt": t.label = "Bluetooth"; t.icon = R.drawable.ic_bluetooth; t.sensitive = true; t.detail = true; break;
            case "dnd": t.label = "Do Not Disturb"; t.icon = R.drawable.ic_dnd; break;
            case "torch": t.label = "Flashlight"; t.icon = R.drawable.ic_torch; break;
            case "rotate": t.label = "Auto-rotate"; t.icon = R.drawable.ic_rotate; break;
            case "saver": t.label = "Battery Saver"; t.icon = R.drawable.ic_saver; break;
            case "airplane": t.label = "Airplane mode"; t.icon = R.drawable.ic_airplane; t.sensitive = true; break;
            case "dark": t.label = "Dark theme"; t.icon = R.drawable.ic_dark; break;
            case "location": t.label = "Location"; t.icon = R.drawable.ic_location; t.sensitive = true; break;
            case "data": t.label = "Mobile data"; t.icon = R.drawable.ic_data; t.sensitive = true; t.detail = true; break;
            case "hotspot": t.label = "Hotspot"; t.icon = R.drawable.ic_hotspot; t.sensitive = true; t.detail = true; break;
            case "nfc": t.label = "NFC"; t.icon = R.drawable.ic_nfc; t.sensitive = true; break;
            case "camera_access": t.label = "Camera access"; t.icon = R.drawable.ic_camera; t.sensitive = true; break;
            case "mic_access": t.label = "Mic access"; t.icon = R.drawable.ic_mic; t.sensitive = true; break;
            case "nightlight": t.label = "Night Light"; t.icon = R.drawable.ic_nightlight; break;
            case "screenshot": t.label = "Screenshot"; t.icon = R.drawable.ic_screenshot; t.action = true; break;
            case "sound": t.label = "Sound"; t.icon = R.drawable.ic_bell; break;
            case "datasaver": t.label = "Data Saver"; t.icon = R.drawable.ic_datasaver; break;
            case "stayawake": t.label = "Stay awake"; t.icon = R.drawable.ic_coffee; break;
            case "dim": t.label = "Extra dim"; t.icon = R.drawable.ic_dim; break;
            case "invert": t.label = "Colour inversion"; t.icon = R.drawable.ic_invert; break;
            case "autobright": t.label = "Auto brightness"; t.icon = R.drawable.ic_autobright; break;
            case "qr": t.label = "Scan QR code"; t.icon = R.drawable.ic_qr; t.action = true; break;
            case "camera": t.label = "Camera"; t.icon = R.drawable.ic_camera; t.action = true; break;
            case "lock": t.label = "Lock screen"; t.icon = R.drawable.ic_lock; t.action = true; break;
            case "alarm": t.label = "Alarm"; t.icon = R.drawable.ic_alarm; t.action = true; break;
            case "calc": t.label = "Calculator"; t.icon = R.drawable.ic_calc; t.action = true; break;
            case "daltonizer": t.label = "Colour correction"; t.icon = R.drawable.ic_palette; break;
            case "sync": t.label = "Auto-sync"; t.icon = R.drawable.ic_sync; break;
            case "adbwifi": t.label = "Wireless debugging"; t.icon = R.drawable.ic_bug; t.sensitive = true; break;
            default: t.label = id; t.icon = R.drawable.ic_settings;
        }
        return t;
    }

    // ---- reading state -------------------------------------------------------------------------

    void refresh() {
        for (Tile t : list) {
            try {
                read(t);
            } catch (Throwable e) {
                Log.w(Shell.TAG, "tile " + t.id, e);
            }
        }
    }

    /** Hidden settings apps may not read (Android 12+); their values come from the shell instead. */
    private final java.util.Map<String, Integer> shellCache = new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.Set<String> shellPending = java.util.concurrent.ConcurrentHashMap.newKeySet();

    private int secure(String key) {
        try {
            return Settings.Secure.getInt(c.getContentResolver(), key, 0);
        } catch (SecurityException e) {
            if (shellPending.add(key)) {
                Shell.background(() -> {
                    String v = Shell.exec("settings get secure " + key);
                    int n = 0;
                    try {
                        n = Integer.parseInt(v.trim());
                    } catch (Throwable ignored) {
                    }
                    Integer old = shellCache.put(key, n);
                    shellPending.remove(key);
                    if (old == null || old != n) {
                        new Handler(Looper.getMainLooper()).post(() -> {
                            refresh();
                            changed();
                        });
                    }
                });
            }
            Integer cached = shellCache.get(key);
            return cached == null ? 0 : cached;
        }
    }

    private static String onOff(boolean on) {
        return on ? "On" : "Off";
    }

    private void read(Tile t) {
        ContentResolver cr = c.getContentResolver();
        switch (t.id) {
            case "wifi": {
                WifiManager wm = c.getSystemService(WifiManager.class);
                t.on = wm.isWifiEnabled();
                String ssid = null;
                if (t.on) {
                    @SuppressWarnings("deprecation")
                    WifiInfo info = wm.getConnectionInfo();
                    if (info != null && info.getNetworkId() != -1) {
                        ssid = info.getSSID();
                        if (ssid != null) {
                            ssid = ssid.replace("\"", "");
                            if (ssid.equals(WifiManager.UNKNOWN_SSID) || ssid.equals("<unknown ssid>")) {
                                ssid = "Connected";
                            }
                        }
                    }
                }
                t.secondary = !t.on ? "Off" : ssid != null ? ssid : "Not connected";
                break;
            }
            case "bt": {
                BluetoothAdapter a = c.getSystemService(BluetoothManager.class).getAdapter();
                t.on = a != null && a.isEnabled();
                t.secondary = onOff(t.on);
                break;
            }
            case "dnd": {
                int f = c.getSystemService(NotificationManager.class).getCurrentInterruptionFilter();
                t.on = f != NotificationManager.INTERRUPTION_FILTER_ALL && f != NotificationManager.INTERRUPTION_FILTER_UNKNOWN;
                t.secondary = onOff(t.on);
                break;
            }
            case "torch":
                t.on = torchOn;
                t.secondary = torchId == null ? "Unavailable" : onOff(t.on);
                break;
            case "rotate":
                t.on = Settings.System.getInt(cr, Settings.System.ACCELEROMETER_ROTATION, 0) == 1;
                t.secondary = onOff(t.on);
                break;
            case "saver":
                t.on = c.getSystemService(PowerManager.class).isPowerSaveMode();
                t.secondary = onOff(t.on);
                break;
            case "airplane":
                t.on = Settings.Global.getInt(cr, Settings.Global.AIRPLANE_MODE_ON, 0) == 1;
                t.secondary = onOff(t.on);
                break;
            case "dark":
                t.on = c.getSystemService(UiModeManager.class).getNightMode() == UiModeManager.MODE_NIGHT_YES;
                t.secondary = onOff(t.on);
                break;
            case "location":
                t.on = c.getSystemService(LocationManager.class).isLocationEnabled();
                t.secondary = onOff(t.on);
                break;
            case "data": {
                TelephonyManager tm = c.getSystemService(TelephonyManager.class);
                boolean on;
                try {
                    on = tm.isDataEnabled();
                } catch (SecurityException e) {
                    on = Settings.Global.getInt(cr, "mobile_data", 0) == 1;
                }
                t.on = on;
                if (tm.getSimState() != TelephonyManager.SIM_STATE_READY) {
                    t.on = false;
                    t.secondary = "No SIM";
                    break;
                }
                String op = tm.getNetworkOperatorName();
                t.secondary = !on ? "Off" : op != null && !op.isEmpty() ? op : "On";
                break;
            }
            case "hotspot":
                t.on = Sys.hotspotOn(c);
                t.secondary = onOff(t.on);
                break;
            case "nfc": {
                NfcAdapter a = NfcAdapter.getDefaultAdapter(c);
                t.on = a != null && a.isEnabled();
                t.secondary = onOff(t.on);
                break;
            }
            case "camera_access":
            case "mic_access": {
                Boolean blocked = Sys.sensorBlocked(t.id.equals("camera_access") ? Sys.SENSOR_CAMERA : Sys.SENSOR_MIC);
                t.on = blocked == null || !blocked;
                t.secondary = blocked == null ? "Unknown" : blocked ? "Blocked" : "Available";
                break;
            }
            case "nightlight":
                t.on = secure("night_display_activated") == 1;
                t.secondary = onOff(t.on);
                break;
            case "sound": {
                int mode = c.getSystemService(AudioManager.class).getRingerMode();
                t.on = mode == AudioManager.RINGER_MODE_NORMAL;
                t.secondary = mode == AudioManager.RINGER_MODE_VIBRATE ? "Vibrate"
                        : mode == AudioManager.RINGER_MODE_SILENT ? "Silent" : "Ring";
                t.icon = mode == AudioManager.RINGER_MODE_VIBRATE ? R.drawable.ic_vibrate
                        : mode == AudioManager.RINGER_MODE_SILENT ? R.drawable.ic_silent : R.drawable.ic_bell;
                break;
            }
            case "datasaver":
                t.on = c.getSystemService(ConnectivityManager.class).getRestrictBackgroundStatus()
                        != ConnectivityManager.RESTRICT_BACKGROUND_STATUS_DISABLED;
                t.secondary = onOff(t.on);
                break;
            case "stayawake":
                t.on = Settings.System.getInt(cr, Settings.System.SCREEN_OFF_TIMEOUT, 30000) == AWAKE_TIMEOUT;
                t.secondary = onOff(t.on);
                break;
            case "dim":
                t.on = secure("reduce_bright_colors_activated") == 1;
                t.secondary = onOff(t.on);
                break;
            case "invert":
                t.on = secure("accessibility_display_inversion_enabled") == 1;
                t.secondary = onOff(t.on);
                break;
            case "daltonizer":
                t.on = secure("accessibility_display_daltonizer_enabled") == 1;
                t.secondary = onOff(t.on);
                break;
            case "autobright":
                t.on = Settings.System.getInt(cr, Settings.System.SCREEN_BRIGHTNESS_MODE, 0) == 1;
                t.secondary = onOff(t.on);
                break;
            case "sync":
                t.on = ContentResolver.getMasterSyncAutomatically();
                t.secondary = onOff(t.on);
                break;
            case "adbwifi":
                t.on = Settings.Global.getInt(cr, "adb_wifi_enabled", 0) == 1;
                t.secondary = onOff(t.on);
                break;
            default:
                t.on = false;
                t.secondary = null;
        }
    }

    Tile get(String id) {
        for (Tile t : list) {
            if (t.id.equals(id)) {
                return t;
            }
        }
        return null;
    }

    // ---- switching -----------------------------------------------------------------------------

    private void putSecure(String key, boolean on) {
        if (shellCache.containsKey(key)) {
            shellCache.put(key, on ? 1 : 0);
        }
        try {
            Settings.Secure.putInt(c.getContentResolver(), key, on ? 1 : 0);
        } catch (Throwable e) {
            Shell.run("settings put secure " + key + " " + (on ? 1 : 0));
        }
    }

    private void putSystem(String key, int value) {
        boolean ok;
        try {
            // ColorOS silently refuses some writes (screen timeout); the shell can always do it.
            ok = Settings.System.putInt(c.getContentResolver(), key, value)
                    && Settings.System.getInt(c.getContentResolver(), key, value - 1) == value;
        } catch (Throwable e) {
            ok = false;
        }
        if (!ok) {
            Shell.run("settings put system " + key + " " + value);
        }
    }

    /** Flips a tile. The state shown changes right away; the real state is read back shortly after. */
    void toggle(Tile t) {
        if (t.action) {
            return;
        }
        boolean to = !t.on;
        t.on = to;
        t.secondary = onOff(to);
        switch (t.id) {
            case "wifi": Shell.run("cmd wifi set-wifi-enabled " + (to ? "enabled" : "disabled")); break;
            case "bt": Shell.run("svc bluetooth " + (to ? "enable" : "disable")); break;
            case "dnd": Shell.run("cmd notification set_dnd " + (to ? "on" : "off")); break;
            case "torch":
                try {
                    if (torchId != null) {
                        cam.setTorchMode(torchId, to);
                    }
                } catch (Throwable e) {
                    Log.w(Shell.TAG, "torch", e);
                }
                break;
            case "rotate": putSystem(Settings.System.ACCELEROMETER_ROTATION, to ? 1 : 0); break;
            case "saver": Shell.run("cmd power set-mode " + (to ? 1 : 0)); break;
            case "airplane": Shell.run("cmd connectivity airplane-mode " + (to ? "enable" : "disable")); break;
            case "dark": Shell.run("cmd uimode night " + (to ? "yes" : "no")); break;
            case "location": Shell.run("cmd location set-location-enabled " + to); break;
            case "data": Shell.run("svc data " + (to ? "enable" : "disable")); break;
            case "hotspot": Shell.background(() -> Sys.setHotspot(to)); break;
            case "nfc": Shell.background(() -> Sys.setNfc(to)); break;
            case "camera_access":
                Sys.setSensorBlocked(Sys.SENSOR_CAMERA, !to);
                t.secondary = to ? "Available" : "Blocked";
                break;
            case "mic_access":
                Sys.setSensorBlocked(Sys.SENSOR_MIC, !to);
                t.secondary = to ? "Available" : "Blocked";
                break;
            case "nightlight": putSecure("night_display_activated", to); break;
            case "sound": {
                // Ring -> Vibrate -> Silent -> Ring
                int mode = c.getSystemService(AudioManager.class).getRingerMode();
                String next = mode == AudioManager.RINGER_MODE_NORMAL ? "VIBRATE"
                        : mode == AudioManager.RINGER_MODE_VIBRATE ? "SILENT" : "NORMAL";
                Shell.run("cmd audio set-ringer-mode " + next);
                t.on = next.equals("NORMAL");
                t.secondary = next.equals("VIBRATE") ? "Vibrate" : next.equals("SILENT") ? "Silent" : "Ring";
                t.icon = next.equals("VIBRATE") ? R.drawable.ic_vibrate
                        : next.equals("SILENT") ? R.drawable.ic_silent : R.drawable.ic_bell;
                break;
            }
            case "datasaver": Shell.run("cmd netpolicy set restrict-background " + to); break;
            case "stayawake": {
                SharedPreferences p = ShadeService.prefs(c);
                if (to) {
                    int cur = Settings.System.getInt(c.getContentResolver(), Settings.System.SCREEN_OFF_TIMEOUT, 30000);
                    if (cur != AWAKE_TIMEOUT) {
                        p.edit().putInt(PREF_AWAKE_PREV, cur).apply();
                    }
                    putSystem(Settings.System.SCREEN_OFF_TIMEOUT, AWAKE_TIMEOUT);
                } else {
                    putSystem(Settings.System.SCREEN_OFF_TIMEOUT, p.getInt(PREF_AWAKE_PREV, 30000));
                }
                break;
            }
            case "dim": putSecure("reduce_bright_colors_activated", to); break;
            case "invert": putSecure("accessibility_display_inversion_enabled", to); break;
            case "daltonizer": putSecure("accessibility_display_daltonizer_enabled", to); break;
            case "autobright": putSystem(Settings.System.SCREEN_BRIGHTNESS_MODE, to ? 1 : 0); break;
            case "sync":
                try {
                    ContentResolver.setMasterSyncAutomatically(to);
                } catch (Throwable e) {
                    Log.w(Shell.TAG, "sync", e);
                }
                break;
            case "adbwifi": Shell.run("settings put global adb_wifi_enabled " + (to ? 1 : 0)); break;
        }
    }

    /** What an action tile opens. {@code locked}: use the version that works over the lock screen. */
    static Intent launchIntent(String id, boolean locked) {
        Intent i;
        switch (id) {
            case "qr": i = new Intent().setComponent(QR_SCANNER); break;
            case "camera":
                i = new Intent(locked ? MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA_SECURE
                        : MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA);
                break;
            case "alarm": i = new Intent(AlarmClock.ACTION_SHOW_ALARMS); break;
            case "calc": i = Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_CALCULATOR); break;
            default: return null;
        }
        return i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    }

    static Intent settingsIntent(Tile t) {
        String action;
        switch (t.id) {
            case "wifi": action = Settings.ACTION_WIFI_SETTINGS; break;
            case "bt": action = Settings.ACTION_BLUETOOTH_SETTINGS; break;
            case "dnd": action = "android.settings.ZEN_MODE_SETTINGS"; break;
            case "rotate":
            case "dark":
            case "stayawake":
            case "autobright": action = Settings.ACTION_DISPLAY_SETTINGS; break;
            case "saver": action = Settings.ACTION_BATTERY_SAVER_SETTINGS; break;
            case "airplane": action = Settings.ACTION_AIRPLANE_MODE_SETTINGS; break;
            case "location": action = Settings.ACTION_LOCATION_SOURCE_SETTINGS; break;
            case "data": action = Settings.ACTION_DATA_ROAMING_SETTINGS; break;
            case "hotspot": action = Settings.ACTION_WIRELESS_SETTINGS; break;
            case "nfc": action = Settings.ACTION_NFC_SETTINGS; break;
            case "camera_access":
            case "mic_access": action = Settings.ACTION_PRIVACY_SETTINGS; break;
            case "nightlight": action = Settings.ACTION_NIGHT_DISPLAY_SETTINGS; break;
            case "sound": action = Settings.ACTION_SOUND_SETTINGS; break;
            case "datasaver": action = Settings.ACTION_DATA_USAGE_SETTINGS; break;
            case "dim": action = "android.settings.REDUCE_BRIGHT_COLORS_SETTINGS"; break;
            case "invert":
            case "daltonizer": action = Settings.ACTION_ACCESSIBILITY_SETTINGS; break;
            case "sync": action = Settings.ACTION_SYNC_SETTINGS; break;
            case "adbwifi": action = Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS; break;
            default: return null;
        }
        return new Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    }

    // ---- brightness -------------------------------------------------------------------------

    /** ColorOS brightness units: 1..18431 on this phone. */
    private static final float B_MIN = 12f;
    private static final float B_MAX = readMax();
    /** Position-to-level curve that matches the ColorOS slider (43% → about a third). */
    private static final double GAMMA = 1.3;
    private long lastWrite;
    /** Real range from the display once read; the constants are the fallback. */
    private float bMin = B_MIN;
    private float bMax = B_MAX;

    private static float readMax() {
        try {
            String v = (String) Class.forName("android.os.SystemProperties")
                    .getMethod("get", String.class, String.class).invoke(null, "sys.oplus.multibrightness", "");
            float f = Float.parseFloat(v);
            return f > 255 ? f : 18431f;
        } catch (Throwable t) {
            return 18431f;
        }
    }

    private boolean autoMode() {
        return Settings.System.getInt(c.getContentResolver(), Settings.System.SCREEN_BRIGHTNESS_MODE, 0) == 1;
    }

    float brightness() {
        // What the screen is really showing, so the slider follows auto brightness like on a Pixel.
        float[] info = Sys.brightnessInfo();
        if (info != null && info[2] > info[1]) {
            bMin = info[1];
            bMax = info[2];
            float lin = Math.max(0f, Math.min(1f, (info[0] - bMin) / (bMax - bMin)));
            return (float) Math.pow(lin, 1.0 / GAMMA);
        }
        float level;
        if (autoMode()) {
            try {
                level = Float.parseFloat(Settings.System.getString(c.getContentResolver(), "screen_auto_brightness_adj"));
            } catch (Throwable t) {
                level = Settings.System.getInt(c.getContentResolver(), Settings.System.SCREEN_BRIGHTNESS, 4000);
            }
        } else {
            level = Settings.System.getInt(c.getContentResolver(), Settings.System.SCREEN_BRIGHTNESS, 4000);
        }
        float lin = Math.max(0f, Math.min(1f, (level - B_MIN) / (B_MAX - B_MIN)));
        return (float) Math.pow(lin, 1.0 / GAMMA);
    }

    void setBrightness(float pos, boolean done) {
        if (Shell.ready()) {
            // Same path as Pixel System UI, in auto and manual mode alike. Writing
            // screen_auto_brightness_adj (below) is ignored by ColorOS 16 while auto is on.
            Sys.setBrightness(bMin + (bMax - bMin) * (float) Math.pow(pos, GAMMA), done);
            return;
        }
        long now = System.currentTimeMillis();
        if (!done && now - lastWrite < 60) {
            return;
        }
        lastWrite = now;
        int level = Math.round(B_MIN + (B_MAX - B_MIN) * (float) Math.pow(pos, GAMMA));
        if (autoMode()) {
            Shell.run("settings put system screen_auto_brightness_adj " + level + ".0");
        } else {
            try {
                Settings.System.putInt(c.getContentResolver(), Settings.System.SCREEN_BRIGHTNESS, level);
            } catch (Throwable t) {
                Shell.run("settings put system screen_brightness " + level);
            }
        }
    }
}
