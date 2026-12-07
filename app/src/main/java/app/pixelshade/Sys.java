package app.pixelshade;

import android.content.Context;
import android.net.wifi.WifiManager;
import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.util.Log;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

import rikka.shizuku.ShizukuBinderWrapper;
import rikka.shizuku.SystemServiceHelper;

/** System services called as the shell user through Shizuku, for things no shell command covers. */
final class Sys {
    private Sys() {
    }

    static final int SENSOR_MIC = 1;
    static final int SENSOR_CAMERA = 2;
    private static final int TOGGLE_TYPE_SOFTWARE = 1;
    private static final int TETHERING_WIFI = 0;
    private static final String SHELL = "com.android.shell";

    private static Object service(String name, String stub) throws ReflectiveOperationException {
        IBinder raw = SystemServiceHelper.getSystemService(name);
        if (raw == null) {
            throw new IllegalStateException("no service " + name);
        }
        return Class.forName(stub + "$Stub").getMethod("asInterface", IBinder.class)
                .invoke(null, new ShizukuBinderWrapper(raw));
    }

    private static Method find(Object o, String name) {
        for (Method m : o.getClass().getMethods()) {
            if (m.getName().equals(name)) {
                return m;
            }
        }
        return null;
    }

    // ---- brightness ---------------------------------------------------------------------------

    /**
     * Reads the brightness the display is really showing, as {current, min, max} in the units the
     * display uses (ColorOS: raw levels such as 12..18431). Null if it can't be read.
     */
    static float[] brightnessInfo() {
        if (!Shell.ready()) {
            return null;
        }
        try {
            Object dm = service("display", "android.hardware.display.IDisplayManager");
            Object bi = dm.getClass().getMethod("getBrightnessInfo", int.class).invoke(dm, 0);
            if (bi == null) {
                return null;
            }
            Class<?> c = bi.getClass();
            return new float[]{c.getField("brightness").getFloat(bi),
                    c.getField("brightnessMinimum").getFloat(bi), c.getField("brightnessMaximum").getFloat(bi)};
        } catch (Throwable t) {
            Log.w(Shell.TAG, "brightnessInfo failed", t);
            return null;
        }
    }

    private static final java.util.concurrent.ExecutorService BRT =
            java.util.concurrent.Executors.newSingleThreadExecutor();
    private static float brtValue;
    private static boolean brtDone;
    private static boolean brtQueued;

    /**
     * Sets brightness the way Pixel's System UI does. While dragging it is a temporary value (the
     * screen follows the finger, nothing is saved); on release it becomes the user's brightness. With
     * auto brightness on, the system then treats it as a correction to the auto level and keeps adapting
     * from there, instead of ignoring the slider. Calls are coalesced on a background thread.
     */
    static void setBrightness(float value, boolean done) {
        synchronized (BRT) {
            brtValue = value;
            brtDone |= done;
            if (brtQueued) {
                return;
            }
            brtQueued = true;
        }
        BRT.execute(() -> {
            float v;
            boolean d;
            synchronized (BRT) {
                v = brtValue;
                d = brtDone;
                brtDone = false;
                brtQueued = false;
            }
            try {
                Object dm = service("display", "android.hardware.display.IDisplayManager");
                dm.getClass().getMethod(d ? "setBrightness" : "setTemporaryBrightness", int.class, float.class)
                        .invoke(dm, 0, v);
            } catch (Throwable t) {
                Log.w(Shell.TAG, "setBrightness failed", t);
            }
        });
    }

    // ---- camera / microphone access ----------------------------------------------------------

    /** True when the camera or mic is blocked; null if it can't be read. */
    static Boolean sensorBlocked(int sensor) {
        if (!Shell.ready()) {
            return null;
        }
        try {
            Object sp = service("sensor_privacy", "android.hardware.ISensorPrivacyManager");
            Method m = sp.getClass().getMethod("isCombinedToggleSensorPrivacyEnabled", int.class);
            return (Boolean) m.invoke(sp, sensor);
        } catch (Throwable t) {
            try {
                Object sp = service("sensor_privacy", "android.hardware.ISensorPrivacyManager");
                Method m = sp.getClass().getMethod("isToggleSensorPrivacyEnabled", int.class, int.class);
                return (Boolean) m.invoke(sp, TOGGLE_TYPE_SOFTWARE, sensor);
            } catch (Throwable t2) {
                Log.w(Shell.TAG, "sensor privacy read failed", t2);
                return null;
            }
        }
    }

    static void setSensorBlocked(int sensor, boolean blocked) {
        Shell.run("cmd sensor_privacy " + (blocked ? "enable" : "disable") + " 0 "
                + (sensor == SENSOR_CAMERA ? "camera" : "microphone"));
    }

    // ---- NFC ---------------------------------------------------------------------------------

    /** `svc nfc` passes the package "android", which this Android rejects for the shell; so call it ourselves. */
    static boolean setNfc(boolean on) {
        try {
            Object nfc = service("nfc", "android.nfc.INfcAdapter");
            Method m = find(nfc, on ? "enable" : "disable");
            Object r = m.invoke(nfc, args(m, true));
            Log.i(Shell.TAG, "nfc " + on + " -> " + r);
            return true;
        } catch (Throwable t) {
            Log.w(Shell.TAG, "nfc " + on + " failed", t);
            return false;
        }
    }

    // ---- hotspot -------------------------------------------------------------------------------

    static boolean hotspotOn(Context c) {
        try {
            WifiManager wm = c.getSystemService(WifiManager.class);
            int state = (int) WifiManager.class.getMethod("getWifiApState").invoke(wm);
            return state == 12 || state == 13; // enabling or enabled
        } catch (Throwable t) {
            return false;
        }
    }

    /** Starts or stops the Wi-Fi hotspot with the saved hotspot name and password. */
    static boolean setHotspot(boolean on) {
        try {
            Object conn = service("tethering", "android.net.ITetheringConnector");
            Object listener = resultListener(on ? "start" : "stop");
            if (on) {
                Object req = Class.forName("android.net.TetheringRequestParcel").getConstructor().newInstance();
                set(req, "tetheringType", TETHERING_WIFI);
                set(req, "showProvisioningUi", true);
                set(req, "exemptFromEntitlementCheck", false);
                set(req, "connectivityScope", 1); // CONNECTIVITY_SCOPE_GLOBAL
                set(req, "uid", 2000);
                set(req, "packageName", SHELL);
                Method m = find(conn, "startTethering");
                m.invoke(conn, args(m, req, listener));
            } else {
                Method m = find(conn, "stopTethering");
                m.invoke(conn, args(m, TETHERING_WIFI, listener));
            }
            return true;
        } catch (Throwable t) {
            Log.w(Shell.TAG, "hotspot " + on + " failed", t);
            return false;
        }
    }

    /** Fills in a tethering call's arguments: the given values by type, our caller package, and nulls. */
    private static Object[] args(Method m, Object... given) {
        Class<?>[] types = m.getParameterTypes();
        Object[] out = new Object[types.length];
        boolean pkgDone = false;
        for (int i = 0; i < types.length; i++) {
            for (Object g : given) {
                if (g != null && box(types[i]).isInstance(g)) {
                    out[i] = g;
                    break;
                }
            }
            if (out[i] == null && types[i] == String.class && !pkgDone) {
                out[i] = SHELL;
                pkgDone = true;
            }
        }
        return out;
    }

    private static Class<?> box(Class<?> c) {
        return c == int.class ? Integer.class : c == boolean.class ? Boolean.class : c;
    }

    private static void set(Object o, String field, Object value) {
        try {
            Field f = o.getClass().getField(field);
            f.setAccessible(true);
            f.set(o, value);
        } catch (Throwable ignored) {
            // the field doesn't exist on this Android version
        }
    }

    /** An IIntResultListener that only logs the result code (0 means it worked). */
    private static Object resultListener(String what) throws ReflectiveOperationException {
        String desc = "android.net.IIntResultListener";
        Binder b = new Binder() {
            @Override
            protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) {
                try {
                    data.enforceInterface(desc);
                    Log.i(Shell.TAG, "hotspot " + what + " result " + data.readInt());
                } catch (Throwable ignored) {
                }
                return true;
            }
        };
        return Class.forName(desc + "$Stub").getMethod("asInterface", IBinder.class).invoke(null, b);
    }
}
