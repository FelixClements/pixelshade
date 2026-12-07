package app.pixelshade;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Person;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Shader;
import android.graphics.drawable.Icon;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.SystemClock;

/**
 * Test hooks for the adb shell only (DUMP permission).
 * - TEST_NOTIFICATION: posts a test notification (supports optional extras: title, text, group, silent, messaging).
 * - TEST_MEDIA (--ez on true|false [--ez playing true|false]): adds/removes a silent test media session.
 */
public class TestReceiver extends BroadcastReceiver {
    private static MediaSession testSession;

    @Override
    public void onReceive(Context c, Intent i) {
        if ("app.pixelshade.TEST_MEDIA".equals(i.getAction())) {
            testMedia(c.getApplicationContext(), i.getBooleanExtra("on", true), i.getBooleanExtra("playing", false));
            return;
        }
        if (i.hasExtra("title") || i.hasExtra("silent") || i.hasExtra("messaging") || i.hasExtra("group")) {
            postRichTest(c, i);
        } else {
            MainActivity.postTest(c);
        }
    }

    private static void postRichTest(Context c, Intent i) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        boolean silent = i.getBooleanExtra("silent", false);
        boolean messaging = i.getBooleanExtra("messaging", false);
        String chId = silent ? "test_silent" : "test";
        nm.createNotificationChannel(new NotificationChannel(chId, silent ? "Silent test" : "Test",
                silent ? NotificationManager.IMPORTANCE_LOW : NotificationManager.IMPORTANCE_DEFAULT));
        PendingIntent pi = PendingIntent.getActivity(c, 0,
                new Intent(c, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        String title = i.getStringExtra("title");
        if (title == null) {
            title = messaging ? "Alex" : "Pixel Shade test";
        }
        String text = i.getStringExtra("text");
        if (text == null) {
            text = messaging ? "Are we still on for dinner at 7?" : "Tap me: this should open the Pixel Shade app.";
        }
        Notification.Builder b = new Notification.Builder(c, chId)
                .setSmallIcon(R.drawable.ic_bell)
                .setContentTitle(title)
                .setContentText(text)
                .setContentIntent(pi)
                .setAutoCancel(true);
        String group = i.getStringExtra("group");
        if (group != null) {
            b.setGroup(group);
        } else if (messaging) {
            b.setGroup("conv_" + title);
        }
        if (messaging) {
            Bitmap av = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888);
            Canvas cv = new Canvas(av);
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setColor(0xFF1E8E3E);
            cv.drawCircle(48, 48, 48, p);
            p.setColor(0xFFFFFFFF);
            p.setTextSize(46);
            p.setTextAlign(Paint.Align.CENTER);
            cv.drawText(title.substring(0, 1).toUpperCase(), 48, 64, p);
            Person sender = new Person.Builder().setName(title).setIcon(Icon.createWithBitmap(av)).build();
            Person me = new Person.Builder().setName("Me").build();
            Notification.MessagingStyle style = new Notification.MessagingStyle(me)
                    .addMessage(text, System.currentTimeMillis(), sender);
            b.setStyle(style).setCategory(Notification.CATEGORY_MESSAGE);
        }
        nm.notify((int) (System.currentTimeMillis() % 100000), b.build());
    }

    private static void testMedia(Context c, boolean on, boolean startPlaying) {
        if (testSession != null) {
            testSession.release();
            testSession = null;
        }
        MediaCard.clearDismissed(c.getPackageName());
        if (!on) {
            return;
        }
        Bitmap art = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888);
        Canvas cv = new Canvas(art);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setShader(new LinearGradient(0, 0, 512, 512, 0xFF0B6E4F, 0xFF08A4BD, Shader.TileMode.CLAMP));
        cv.drawRect(0, 0, 512, 512, p);
        p.setShader(null);
        p.setColor(0xFFF2D0A4);
        cv.drawCircle(330, 200, 110, p);

        MediaSession s = new MediaSession(c, "PixelShadeTest");
        s.setMetadata(new MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, "Test track")
                .putString(MediaMetadata.METADATA_KEY_ARTIST, "Pixel Shade")
                .putLong(MediaMetadata.METADATA_KEY_DURATION, 240_000)
                .putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, art)
                .build());
        final long[] pos = {75_000};
        Runnable[] set = new Runnable[1];
        boolean[] playing = {startPlaying};
        set[0] = () -> s.setPlaybackState(new PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_SEEK_TO
                        | PlaybackState.ACTION_SKIP_TO_NEXT | PlaybackState.ACTION_SKIP_TO_PREVIOUS)
                .setState(playing[0] ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED, pos[0], 1f,
                        SystemClock.elapsedRealtime())
                .build());
        s.setCallback(new MediaSession.Callback() {
            @Override
            public void onPlay() {
                playing[0] = true;
                set[0].run();
            }

            @Override
            public void onPause() {
                playing[0] = false;
                set[0].run();
            }

            @Override
            public void onSeekTo(long p) {
                pos[0] = p;
                set[0].run();
            }
        });
        set[0].run();
        s.setActive(true);
        testSession = s;
    }
}
