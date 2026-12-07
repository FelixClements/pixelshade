package app.pixelshade;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Shader;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.SystemClock;

/**
 * Test hooks for the adb shell only (DUMP permission). TEST_NOTIFICATION posts the test notification,
 * so the lock-screen flow can be tested without unlocking. TEST_MEDIA (--ez on true|false) adds or
 * removes a silent test media session, so the player carousel can be tested without touching the
 * music that is really playing.
 */
public class TestReceiver extends BroadcastReceiver {
    private static MediaSession testSession;

    @Override
    public void onReceive(Context c, Intent i) {
        if ("app.pixelshade.TEST_MEDIA".equals(i.getAction())) {
            testMedia(c.getApplicationContext(), i.getBooleanExtra("on", true));
            return;
        }
        MainActivity.postTest(c);
    }

    private static void testMedia(Context c, boolean on) {
        if (testSession != null) {
            testSession.release();
            testSession = null;
        }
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
        boolean[] playing = {false};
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
