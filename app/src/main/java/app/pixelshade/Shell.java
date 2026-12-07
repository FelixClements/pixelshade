package app.pixelshade;

import android.content.pm.PackageManager;
import android.os.Binder;
import android.os.IBinder;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import rikka.shizuku.Shizuku;
import rikka.shizuku.ShizukuBinderWrapper;
import rikka.shizuku.SystemServiceHelper;

/** Runs things as the shell user through Shizuku. */
final class Shell {
    static final String TAG = "PixelShade";

    /** StatusBarManager.DISABLE_EXPAND: stops the ColorOS shade from being pulled down. */
    private static final int DISABLE_EXPAND = 0x00010000;

    /**
     * The status bar service keeps our block only while this token lives. If this app dies,
     * the system drops the block on its own and the ColorOS shade works again.
     */
    private static final IBinder TOKEN = new Binder("pixelshade-disable");

    private static final ExecutorService EX = Executors.newSingleThreadExecutor();
    private static Process sh;
    private static OutputStream shIn;

    static boolean ready() {
        try {
            return Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) {
            return false;
        }
    }

    private static Process newProcess(String... cmd) throws ReflectiveOperationException {
        Method m = Shizuku.class.getDeclaredMethod("newProcess", String[].class, String[].class, String.class);
        m.setAccessible(true);
        return (Process) m.invoke(null, cmd, null, null);
    }

    /** Fire-and-forget command on a long-lived shell, so it starts fast. */
    static void run(String cmd) {
        EX.execute(() -> {
            for (int attempt = 0; attempt < 2; attempt++) {
                try {
                    if (sh == null) {
                        sh = newProcess("sh");
                        shIn = sh.getOutputStream();
                        drain(sh.getInputStream());
                        drain(sh.getErrorStream());
                    }
                    shIn.write((cmd + "\n").getBytes(StandardCharsets.UTF_8));
                    shIn.flush();
                    return;
                } catch (Throwable t) {
                    Log.w(TAG, "shell run failed: " + cmd, t);
                    sh = null;
                }
            }
        });
    }

    private static void drain(InputStream in) {
        Thread t = new Thread(() -> {
            byte[] buf = new byte[4096];
            try {
                int n;
                while ((n = in.read(buf)) > 0) {
                    Log.d(TAG, "sh: " + new String(buf, 0, n, StandardCharsets.UTF_8).trim());
                }
            } catch (Throwable ignored) {
            }
        });
        t.setDaemon(true);
        t.start();
    }

    /** Blocking command with output. Call off the main thread. */
    static String exec(String cmd) {
        try {
            Process p = newProcess("sh", "-c", cmd);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            InputStream in = p.getInputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            p.waitFor();
            return out.toString(StandardCharsets.UTF_8.name());
        } catch (Throwable t) {
            Log.w(TAG, "exec failed: " + cmd, t);
            return null;
        }
    }

    static void background(Runnable r) {
        EX.execute(r);
    }

    private static Object statusBar() throws ReflectiveOperationException {
        IBinder raw = SystemServiceHelper.getSystemService("statusbar");
        return Class.forName("com.android.internal.statusbar.IStatusBarService$Stub")
                .getMethod("asInterface", IBinder.class).invoke(null, new ShizukuBinderWrapper(raw));
    }

    /** Blocks (or unblocks) pulling down the ColorOS shade. */
    static boolean blockSystemShade(boolean block) {
        try {
            Object sb = statusBar();
            for (Method m : sb.getClass().getMethods()) {
                if (m.getName().equals("disable") && m.getParameterCount() == 3) {
                    m.invoke(sb, block ? DISABLE_EXPAND : 0, TOKEN, "com.android.shell");
                    Log.i(TAG, "system shade blocked=" + block);
                    return true;
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "blockSystemShade failed", t);
        }
        return false;
    }

    /** Collapses the ColorOS shade if it happens to be open. */
    static void collapseSystemShade() {
        try {
            Object sb = statusBar();
            sb.getClass().getMethod("collapsePanels").invoke(sb);
        } catch (Throwable t) {
            Log.w(TAG, "collapse failed", t);
        }
    }

    /** One-time permissions this app needs; all idempotent. */
    static void grantAll(String pkg) {
        exec("pm grant " + pkg + " android.permission.WRITE_SECURE_SETTINGS;"
                + " appops set " + pkg + " WRITE_SETTINGS allow;"
                + " pm grant " + pkg + " android.permission.ACCESS_FINE_LOCATION;"
                + " pm grant " + pkg + " android.permission.ACCESS_COARSE_LOCATION;"
                + " pm grant " + pkg + " android.permission.BLUETOOTH_CONNECT;"
                + " pm grant " + pkg + " android.permission.POST_NOTIFICATIONS;"
                + " cmd notification allow_listener " + pkg + "/" + pkg + ".NotifService;"
                + " cmd deviceidle whitelist +" + pkg);
    }
}
