package app.pixelshade;

import android.content.ComponentName;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** The media player card, like the one in Pixel Quick Settings. */
final class MediaCard {
    private final Shade shade;
    private final Context c;
    private final Pal p;
    private final Handler h = new Handler(Looper.getMainLooper());
    private MediaController controller;
    private final MediaController.Callback cb = new MediaController.Callback() {
        @Override
        public void onPlaybackStateChanged(PlaybackState state) {
            shade.refreshMedia();
        }

        @Override
        public void onMetadataChanged(MediaMetadata metadata) {
            shade.refreshMedia();
        }

        @Override
        public void onSessionDestroyed() {
            shade.refreshMedia();
        }
    };
    private ProgressBar progress;
    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            updateProgress();
            h.postDelayed(this, 1000);
        }
    };

    MediaCard(Shade shade, Context c, Pal p) {
        this.shade = shade;
        this.c = c;
        this.p = p;
    }

    /** Packages that currently have a media session, so their notification is not shown twice. */
    Set<String> packages() {
        Set<String> s = new HashSet<>();
        if (controller != null) {
            s.add(controller.getPackageName());
        }
        return s;
    }

    MediaController pick() {
        try {
            MediaSessionManager msm = c.getSystemService(MediaSessionManager.class);
            List<MediaController> list = msm.getActiveSessions(new ComponentName(c, NotifService.class));
            MediaController best = null;
            for (MediaController mc : list) {
                PlaybackState st = mc.getPlaybackState();
                if (mc.getMetadata() == null || st == null) {
                    continue;
                }
                if (st.getState() == PlaybackState.STATE_PLAYING) {
                    return mc;
                }
                if (best == null && st.getState() != PlaybackState.STATE_NONE && st.getState() != PlaybackState.STATE_STOPPED) {
                    best = mc;
                }
            }
            return best;
        } catch (Throwable t) {
            Log.w(Shell.TAG, "media sessions unavailable", t);
            return null;
        }
    }

    void release() {
        h.removeCallbacks(tick);
        if (controller != null) {
            controller.unregisterCallback(cb);
            controller = null;
        }
    }

    /** Builds the card for the current session, or returns null if nothing is playing. */
    View build(boolean compact, boolean locked) {
        MediaController mc = pick();
        if (controller == null || mc == null || !controller.getSessionToken().equals(mc.getSessionToken())) {
            if (controller != null) {
                controller.unregisterCallback(cb);
            }
            controller = mc;
            if (mc != null) {
                mc.registerCallback(cb, h);
            }
        }
        h.removeCallbacks(tick);
        if (mc == null) {
            return null;
        }
        MediaMetadata md = mc.getMetadata();
        PlaybackState st = mc.getPlaybackState();
        boolean playing = st != null && st.getState() == PlaybackState.STATE_PLAYING;

        FrameLayout card = new FrameLayout(c);
        Ui.roundClip(card, 24);
        card.setBackground(Ui.rect(p.tileOn, 24));
        Bitmap art = md.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART);
        if (art == null) {
            art = md.getBitmap(MediaMetadata.METADATA_KEY_ART);
        }
        boolean light = art == null && !p.dark;
        int fg = art != null ? 0xFFFFFFFF : p.tileOnFg;
        int fg2 = art != null ? 0xCCFFFFFF : p.tileOnFg2;
        if (art != null) {
            ImageView bg = new ImageView(c);
            bg.setImageBitmap(art);
            bg.setScaleType(ImageView.ScaleType.CENTER_CROP);
            card.addView(bg, new FrameLayout.LayoutParams(Ui.MATCH, Ui.MATCH));
            View shadeV = new View(c);
            shadeV.setBackground(new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                    new int[]{0xE6000000, 0x99000000, 0x66000000}));
            card.addView(shadeV, new FrameLayout.LayoutParams(Ui.MATCH, Ui.MATCH));
        }

        LinearLayout content = Ui.column(c);
        content.setPadding(Ui.dp(18), Ui.dp(14), Ui.dp(14), Ui.dp(12));
        card.addView(content, new FrameLayout.LayoutParams(Ui.MATCH, Ui.WRAP));

        TextView app = Ui.line(c, 12, fg2, 500);
        app.setText(shade.appName(mc.getPackageName()));
        content.addView(app);

        LinearLayout main = Ui.row(c);
        LinearLayout text = Ui.column(c);
        TextView title = Ui.line(c, 16, fg, 500);
        CharSequence t = md.getText(MediaMetadata.METADATA_KEY_TITLE);
        title.setText(t != null ? t : "");
        text.addView(title);
        TextView artist = Ui.line(c, 14, fg2, 400);
        CharSequence a = md.getText(MediaMetadata.METADATA_KEY_ARTIST);
        if (a == null) {
            a = md.getText(MediaMetadata.METADATA_KEY_ALBUM_ARTIST);
        }
        artist.setText(a != null ? a : "");
        text.addView(artist, Ui.lp(Ui.WRAP, Ui.WRAP, 0, Ui.dp(4), 0, 0));
        main.addView(text, Ui.lp(0, Ui.WRAP, 1));

        int btnRipple = 0x33FFFFFF;
        ImageView prev = Ui.iconButton(c, R.drawable.ic_prev, fg, 0, btnRipple);
        prev.setOnClickListener(v -> mc.getTransportControls().skipToPrevious());
        ImageView play = Ui.iconButton(c, playing ? R.drawable.ic_pause : R.drawable.ic_play,
                art != null ? 0xFF000000 : p.tileOn, art != null ? 0xFFFFFFFF : p.tileOnFg, btnRipple);
        play.setOnClickListener(v -> {
            if (playing) {
                mc.getTransportControls().pause();
            } else {
                mc.getTransportControls().play();
            }
        });
        ImageView next = Ui.iconButton(c, R.drawable.ic_next, fg, 0, btnRipple);
        next.setOnClickListener(v -> mc.getTransportControls().skipToNext());
        main.addView(prev, Ui.lp(Ui.dp(44), Ui.dp(44)));
        main.addView(play, Ui.lp(Ui.dp(52), Ui.dp(52), Ui.dp(4), 0, Ui.dp(4), 0));
        main.addView(next, Ui.lp(Ui.dp(44), Ui.dp(44)));
        content.addView(main, Ui.lp(Ui.MATCH, Ui.WRAP, 0, Ui.dp(compact ? 4 : 18), 0, 0));

        long dur = md.getLong(MediaMetadata.METADATA_KEY_DURATION);
        if (!compact && dur > 0) {
            progress = new ProgressBar(c, null, android.R.attr.progressBarStyleHorizontal);
            progress.setMax((int) Math.min(Integer.MAX_VALUE, dur));
            progress.setProgressTintList(android.content.res.ColorStateList.valueOf(fg));
            progress.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(Ui.alpha(fg, 0.3f)));
            content.addView(progress, Ui.lp(Ui.MATCH, Ui.dp(4), 0, Ui.dp(12), Ui.dp(4), Ui.dp(2)));
            updateProgress();
            if (playing) {
                h.postDelayed(tick, 1000);
            }
        } else {
            progress = null;
        }

        card.setClickable(true);
        card.setOnClickListener(v -> {
            if (mc.getSessionActivity() != null) {
                shade.closeThen(locked, () -> shade.sendIntent(mc.getSessionActivity()));
            }
        });
        if (light) {
            card.setElevation(0);
        }
        card.setForegroundGravity(Gravity.FILL);
        return card;
    }

    private void updateProgress() {
        if (progress == null || controller == null) {
            return;
        }
        PlaybackState st = controller.getPlaybackState();
        if (st == null) {
            return;
        }
        long pos = st.getPosition();
        if (st.getState() == PlaybackState.STATE_PLAYING) {
            long dt = android.os.SystemClock.elapsedRealtime() - st.getLastPositionUpdateTime();
            pos += (long) (dt * st.getPlaybackSpeed());
        }
        progress.setProgress((int) Math.max(0, Math.min(progress.getMax(), pos)));
    }
}
