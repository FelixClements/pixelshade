package app.pixelshade;

import android.app.NotificationManager;
import android.app.UiModeManager;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.content.Context;
import android.content.Intent;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.location.LocationManager;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.telephony.TelephonyManager;
import android.util.Log;

import java.util.ArrayList;
import java.util.List;

/** The Quick Settings tiles: reading their state and switching them. */
final class Tiles {
    static final String[] ORDER = {"wifi", "bt", "dnd", "torch", "rotate", "saver", "airplane", "dark", "location", "data"};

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
        for (String id : ORDER) {
            list.add(make(id));
        }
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
    }

    private void changed() {
        if (onChange != null) {
            onChange.run();
        }
    }

    private static Tile make(String id) {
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
            default: t.label = id; t.icon = R.drawable.ic_settings;
        }
        return t;
    }

    void refresh() {
        for (Tile t : list) {
            try {
                read(t);
            } catch (Throwable e) {
                Log.w(Shell.TAG, "tile " + t.id, e);
            }
        }
    }

    private void read(Tile t) {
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
                t.secondary = t.on ? "On" : "Off";
                break;
            }
            case "dnd": {
                int f = c.getSystemService(NotificationManager.class).getCurrentInterruptionFilter();
                t.on = f != NotificationManager.INTERRUPTION_FILTER_ALL && f != NotificationManager.INTERRUPTION_FILTER_UNKNOWN;
                t.secondary = t.on ? "On" : "Off";
                break;
            }
            case "torch":
                t.on = torchOn;
                t.secondary = torchId == null ? "Unavailable" : t.on ? "On" : "Off";
                break;
            case "rotate":
                t.on = Settings.System.getInt(c.getContentResolver(), Settings.System.ACCELEROMETER_ROTATION, 0) == 1;
                t.secondary = t.on ? "On" : "Off";
                break;
            case "saver":
                t.on = c.getSystemService(PowerManager.class).isPowerSaveMode();
                t.secondary = t.on ? "On" : "Off";
                break;
            case "airplane":
                t.on = Settings.Global.getInt(c.getContentResolver(), Settings.Global.AIRPLANE_MODE_ON, 0) == 1;
                t.secondary = t.on ? "On" : "Off";
                break;
            case "dark":
                t.on = c.getSystemService(UiModeManager.class).getNightMode() == UiModeManager.MODE_NIGHT_YES;
                t.secondary = t.on ? "On" : "Off";
                break;
            case "location":
                t.on = c.getSystemService(LocationManager.class).isLocationEnabled();
                t.secondary = t.on ? "On" : "Off";
                break;
            case "data": {
                TelephonyManager tm = c.getSystemService(TelephonyManager.class);
                boolean on;
                try {
                    on = tm.isDataEnabled();
                } catch (SecurityException e) {
                    on = Settings.Global.getInt(c.getContentResolver(), "mobile_data", 0) == 1;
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

    /** Flips a tile. The state shown changes right away; the real state is read back shortly after. */
    void toggle(Tile t) {
        boolean to = !t.on;
        t.on = to;
        t.secondary = to ? "On" : "Off";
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
            case "rotate":
                try {
                    Settings.System.putInt(c.getContentResolver(), Settings.System.ACCELEROMETER_ROTATION, to ? 1 : 0);
                } catch (Throwable e) {
                    Shell.run("settings put system accelerometer_rotation " + (to ? 1 : 0));
                }
                break;
            case "saver": Shell.run("cmd power set-mode " + (to ? 1 : 0)); break;
            case "airplane": Shell.run("cmd connectivity airplane-mode " + (to ? "enable" : "disable")); break;
            case "dark": Shell.run("cmd uimode night " + (to ? "yes" : "no")); break;
            case "location": Shell.run("cmd location set-location-enabled " + to); break;
            case "data": Shell.run("svc data " + (to ? "enable" : "disable")); break;
        }
    }

    static Intent settingsIntent(Tile t) {
        String action;
        switch (t.id) {
            case "wifi": action = Settings.ACTION_WIFI_SETTINGS; break;
            case "bt": action = Settings.ACTION_BLUETOOTH_SETTINGS; break;
            case "dnd": action = "android.settings.ZEN_MODE_SETTINGS"; break;
            case "rotate":
            case "dark": action = Settings.ACTION_DISPLAY_SETTINGS; break;
            case "saver": action = Settings.ACTION_BATTERY_SAVER_SETTINGS; break;
            case "airplane": action = Settings.ACTION_AIRPLANE_MODE_SETTINGS; break;
            case "location": action = Settings.ACTION_LOCATION_SOURCE_SETTINGS; break;
            case "data": action = Settings.ACTION_DATA_ROAMING_SETTINGS; break;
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
