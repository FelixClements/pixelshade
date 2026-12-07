package app.pixelshade;

import android.animation.ValueAnimator;
import android.app.Notification;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.Icon;
import android.graphics.drawable.RippleDrawable;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.MediaRouter2;
import android.media.session.MediaController;
import android.media.session.MediaSession;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.service.notification.StatusBarNotification;
import android.text.TextUtils;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The media players, like the Pixel shade's: one card per media session in a swipeable carousel with
 * page dots. Each card has the album art behind a scrim in colours taken from the art, the app icon
 * and output switcher chip on top, title, artist and a big play/pause button, and a squiggly seek
 * bar between previous and next (or the app's own actions when it has no previous/next).
 */
final class MediaCard {
    private static final String RESERVE_PREV = "android.media.playback.ALWAYS_RESERVE_SPACE_FOR.ACTION_SKIP_TO_PREVIOUS";
    private static final String RESERVE_NEXT = "android.media.playback.ALWAYS_RESERVE_SPACE_FOR.ACTION_SKIP_TO_NEXT";
    private static final int RIPPLE = 0x33FFFFFF;
    private static final Map<String, MediaColors> COLOR_CACHE = new LinkedHashMap<String, MediaColors>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, MediaColors> e) {
            return size() > 16;
        }
    };

    private final Shade shade;
    private final Context c;
    private final Pal p;
    private final Handler h = new Handler(Looper.getMainLooper());
    private final LinkedHashMap<MediaSession.Token, Player> players = new LinkedHashMap<>();
    private final Map<String, Drawable> iconCache = new HashMap<>();
    private LinearLayout root;
    private MediaViews.Pager pager;
    private LinearLayout dots;
    private boolean locked;

    MediaCard(Shade shade, Context c, Pal p) {
        this.shade = shade;
        this.c = c;
        this.p = p;
    }

    /** Packages that currently have a player, so their media notification is not shown twice. */
    Set<String> packages() {
        Set<String> s = new HashSet<>();
        for (Player pl : players.values()) {
            s.add(pl.mc.getPackageName());
        }
        return s;
    }

    /** Sessions worth a player: playing ones first, then paused ones; one per app and title. */
    private List<MediaController> sessions() {
        List<MediaController> playing = new ArrayList<>();
        List<MediaController> other = new ArrayList<>();
        try {
            MediaSessionManager msm = c.getSystemService(MediaSessionManager.class);
            Set<String> seen = new HashSet<>();
            for (MediaController mc : msm.getActiveSessions(new ComponentName(c, NotifService.class))) {
                PlaybackState st = mc.getPlaybackState();
                MediaMetadata md = mc.getMetadata();
                if (st == null || md == null) {
                    continue;
                }
                int s = st.getState();
                if (s == PlaybackState.STATE_NONE || s == PlaybackState.STATE_STOPPED || s == PlaybackState.STATE_ERROR) {
                    continue;
                }
                CharSequence title = md.getText(MediaMetadata.METADATA_KEY_TITLE);
                if (TextUtils.isEmpty(title)) {
                    continue;
                }
                if (!seen.add(mc.getPackageName() + "\n" + title)) {
                    continue;
                }
                (s == PlaybackState.STATE_PLAYING ? playing : other).add(mc);
            }
        } catch (Throwable t) {
            Log.w(Shell.TAG, "media sessions unavailable", t);
        }
        playing.addAll(other);
        return playing;
    }

    /** Updates the players in place and returns the carousel, or null when nothing is playing. */
    View update(boolean locked) {
        this.locked = locked;
        List<MediaController> found = sessions();
        if (root == null) {
            root = Ui.column(c);
            pager = new MediaViews.Pager(c);
            pager.listener = page -> updateDots();
            root.addView(pager, Ui.lp(Ui.MATCH, Ui.WRAP));
            dots = Ui.row(c);
            dots.setGravity(Gravity.CENTER);
            root.addView(dots, Ui.lp(Ui.MATCH, Ui.WRAP, 0, Ui.dp(8), 0, 0));
        }

        Map<MediaSession.Token, MediaController> now = new LinkedHashMap<>();
        for (MediaController mc : found) {
            now.put(mc.getSessionToken(), mc);
        }
        Player current = pager.getChildCount() > 0 && pager.page() < pager.getChildCount()
                ? (Player) pager.getChildAt(pager.page()) : null;
        boolean changed = false;
        for (Iterator<Map.Entry<MediaSession.Token, Player>> it = players.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<MediaSession.Token, Player> e = it.next();
            if (!now.containsKey(e.getKey())) {
                e.getValue().release();
                it.remove();
                changed = true;
            }
        }
        // Existing players keep their place while the shade is open (like the Pixel, which only reorders
        // when the shade is hidden), so a card never jumps away under the finger. New ones go at the end.
        for (Map.Entry<MediaSession.Token, MediaController> e : now.entrySet()) {
            if (!players.containsKey(e.getKey())) {
                players.put(e.getKey(), new Player(e.getValue()));
                changed = true;
            }
        }
        Map<String, Drawable> smallIcons = smallIcons();
        for (Player pl : players.values()) {
            pl.bind(smallIcons.get(pl.mc.getPackageName()));
        }
        if (changed) {
            pager.removeAllViews();
            int page = 0;
            int i = 0;
            for (Player pl : players.values()) {
                pager.addView(pl);
                if (pl == current) {
                    page = i;
                }
                i++;
            }
            pager.setPage(page, false);
        }
        updateDots();
        return players.isEmpty() ? null : root;
    }

    void release() {
        for (Player pl : players.values()) {
            pl.release();
        }
        players.clear();
        if (pager != null) {
            pager.removeAllViews();
        }
    }

    private void updateDots() {
        if (dots == null) {
            return;
        }
        dots.removeAllViews();
        int n = pager.getChildCount();
        dots.setVisibility(n > 1 ? View.VISIBLE : View.GONE);
        if (n < 2) {
            return;
        }
        for (int i = 0; i < n; i++) {
            View d = new View(c);
            boolean cur = i == pager.page();
            d.setBackground(Ui.oval(cur ? p.onScrim : Ui.alpha(p.onScrimVariant, 0.4f)));
            dots.addView(d, Ui.lp(Ui.dp(6), Ui.dp(6), Ui.dp(3), 0, Ui.dp(3), 0));
        }
    }

    /** The small (status bar) icon of each app's media notification, as the Pixel player shows it. */
    private Map<String, Drawable> smallIcons() {
        Map<String, Drawable> m = new HashMap<>();
        NotifService ns = NotifService.instance;
        if (ns == null) {
            return m;
        }
        try {
            for (StatusBarNotification s : ns.getActiveNotifications()) {
                Notification n = s.getNotification();
                if (m.containsKey(s.getPackageName()) || !n.extras.containsKey(Notification.EXTRA_MEDIA_SESSION)) {
                    continue;
                }
                Icon ic = n.getSmallIcon();
                Drawable d = ic != null ? ic.loadDrawable(c) : null;
                if (d != null) {
                    m.put(s.getPackageName(), d);
                }
            }
        } catch (Throwable t) {
            Log.w(Shell.TAG, "media icons", t);
        }
        return m;
    }

    /** True for a proper status bar icon (a silhouette with transparency), false for a filled square. */
    private static boolean isMask(Drawable d) {
        try {
            Bitmap b = Bitmap.createBitmap(24, 24, Bitmap.Config.ARGB_8888);
            android.graphics.Canvas cv = new android.graphics.Canvas(b);
            d.setBounds(0, 0, 24, 24);
            d.draw(cv);
            int clear = 0;
            for (int y = 0; y < 24; y++) {
                for (int x = 0; x < 24; x++) {
                    if ((b.getPixel(x, y) >>> 24) < 100) {
                        clear++;
                    }
                }
            }
            return clear > 24 * 24 / 5;
        } catch (Throwable t) {
            return true;
        }
    }

    private Drawable actionIcon(String pkg, int res) {
        String k = pkg + ":" + res;
        if (iconCache.containsKey(k)) {
            return iconCache.get(k);
        }
        Drawable d = null;
        try {
            d = Icon.createWithResource(pkg, res).loadDrawable(c);
        } catch (Throwable ignored) {
        }
        iconCache.put(k, d);
        return d;
    }

    /** Where media plays: icon and name for the output chip. */
    private Object[] output(MediaController mc) {
        try {
            MediaController.PlaybackInfo pi = mc.getPlaybackInfo();
            if (pi != null && pi.getPlaybackType() == MediaController.PlaybackInfo.PLAYBACK_TYPE_REMOTE) {
                return new Object[]{R.drawable.ic_cast, "Cast"};
            }
            AudioManager am = c.getSystemService(AudioManager.class);
            AudioDeviceInfo bt = null;
            AudioDeviceInfo wired = null;
            for (AudioDeviceInfo d : am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
                switch (d.getType()) {
                    case AudioDeviceInfo.TYPE_BLUETOOTH_A2DP:
                    case AudioDeviceInfo.TYPE_BLE_HEADSET:
                    case AudioDeviceInfo.TYPE_BLE_SPEAKER:
                        if (bt == null) {
                            bt = d;
                        }
                        break;
                    case AudioDeviceInfo.TYPE_WIRED_HEADPHONES:
                    case AudioDeviceInfo.TYPE_WIRED_HEADSET:
                    case AudioDeviceInfo.TYPE_USB_HEADSET:
                        if (wired == null) {
                            wired = d;
                        }
                        break;
                    default:
                        break;
                }
            }
            if (bt != null) {
                CharSequence n = bt.getProductName();
                return new Object[]{bt.getType() == AudioDeviceInfo.TYPE_BLE_SPEAKER ? R.drawable.ic_speaker : R.drawable.ic_headphones,
                        TextUtils.isEmpty(n) ? "Bluetooth" : n};
            }
            if (wired != null) {
                return new Object[]{R.drawable.ic_headphones,
                        wired.getType() == AudioDeviceInfo.TYPE_USB_HEADSET ? "USB headphones" : "Wired headphones"};
            }
        } catch (Throwable t) {
            Log.w(Shell.TAG, "media output", t);
        }
        return new Object[]{R.drawable.ic_phone, "This phone"};
    }

    /** Opens the system output switcher (falls back to Bluetooth settings). */
    private void openOutputSwitcher(String pkg) {
        // ColorOS ignores the per-app switcher (LAUNCH_MEDIA_OUTPUT_DIALOG) and MediaRouter2's request,
        // but SystemUI's system-wide switcher opens when the broadcast comes from the shell.
        if (Shell.ready()) {
            Shell.run("am broadcast -a com.android.systemui.action.LAUNCH_SYSTEM_MEDIA_OUTPUT_DIALOG"
                    + " -n com.android.systemui/.media.dialog.MediaOutputDialogReceiver");
            return;
        }
        boolean shown = false;
        try {
            shown = MediaRouter2.getInstance(c).showSystemOutputSwitcher();
        } catch (Throwable t) {
            Log.w(Shell.TAG, "output switcher", t);
        }
        if (!shown) {
            shade.startUnlocked(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        }
    }

    // ---- one player --------------------------------------------------------------------------

    private final class Player extends FrameLayout {
        final MediaController mc;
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
        private final MediaViews.ArtDrawable bg = new MediaViews.ArtDrawable();
        private final ImageView appIcon;
        private final LinearLayout chip;
        private final ImageView chipIcon;
        private final TextView chipText;
        private final TextView title;
        private final TextView artist;
        private final ImageView play;
        private final GradientDrawable playBg = new GradientDrawable();
        private final ImageView[] slots = new ImageView[4];
        private final MediaViews.Seek seek;
        private String artKey;
        private MediaColors col;
        private Boolean wasPlaying;
        private ValueAnimator morph;

        Player(MediaController mc) {
            super(c);
            this.mc = mc;
            mc.registerCallback(cb, h);
            Ui.roundClip(this, 28);
            setBackground(bg);
            setForeground(new RippleDrawable(ColorStateList.valueOf(RIPPLE), null, Ui.rect(0xFFFFFFFF, 28)));
            setClickable(true);
            setOnClickListener(v -> {
                if (mc.getSessionActivity() != null) {
                    shade.closeThen(locked, () -> shade.sendIntent(mc.getSessionActivity()));
                }
            });

            LinearLayout col = Ui.column(c);
            col.setPadding(Ui.dp(20), Ui.dp(16), Ui.dp(16), Ui.dp(10));
            addView(col, new LayoutParams(Ui.MATCH, Ui.WRAP));

            // top: app icon and output chip
            LinearLayout top = Ui.row(c);
            appIcon = new ImageView(c);
            appIcon.setScaleType(ImageView.ScaleType.FIT_CENTER);
            top.addView(appIcon, Ui.lp(Ui.dp(22), Ui.dp(22)));
            top.addView(new View(c), Ui.lp(0, 1, 1));
            chip = Ui.row(c);
            chip.setPadding(Ui.dp(10), 0, Ui.dp(12), 0);
            chip.setClickable(true);
            chipIcon = new ImageView(c);
            chip.addView(chipIcon, Ui.lp(Ui.dp(16), Ui.dp(16)));
            chipText = Ui.line(c, 13, 0xFF000000, 500);
            chipText.setMaxWidth(Ui.dp(150));
            chip.addView(chipText, Ui.lp(Ui.WRAP, Ui.WRAP, Ui.dp(6), 0, 0, 0));
            chip.setOnClickListener(v -> shade.closeThen(locked, () -> openOutputSwitcher(mc.getPackageName())));
            top.addView(chip, Ui.lp(Ui.WRAP, Ui.dp(30)));
            col.addView(top, Ui.lp(Ui.MATCH, Ui.dp(30)));

            // middle: title, artist and play/pause
            LinearLayout mid = Ui.row(c);
            LinearLayout text = Ui.column(c);
            title = Ui.line(c, 17, 0xFFFFFFFF, 500);
            text.addView(title);
            artist = Ui.line(c, 14, 0xCCFFFFFF, 400);
            text.addView(artist, Ui.lp(Ui.WRAP, Ui.WRAP, 0, Ui.dp(5), 0, 0));
            mid.addView(text, Ui.lp(0, Ui.WRAP, 1));
            play = new ImageView(c);
            play.setPadding(Ui.dp(16), Ui.dp(16), Ui.dp(16), Ui.dp(16));
            play.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33000000), playBg, null));
            play.setClickable(true);
            play.setOnClickListener(v -> {
                PlaybackState st = mc.getPlaybackState();
                if (st != null && st.getState() == PlaybackState.STATE_PLAYING) {
                    mc.getTransportControls().pause();
                } else {
                    mc.getTransportControls().play();
                }
            });
            mid.addView(play, Ui.lp(Ui.dp(56), Ui.dp(56), Ui.dp(12), 0, 0, 0));
            col.addView(mid, Ui.lp(Ui.MATCH, Ui.WRAP, 0, Ui.dp(14), 0, 0));

            // bottom: previous, seek bar, next and up to two custom actions
            LinearLayout bottom = Ui.row(c);
            bottom.setGravity(Gravity.TOP);
            seek = new MediaViews.Seek(c);
            for (int i = 0; i < slots.length; i++) {
                ImageView b = Ui.iconButton(c, R.drawable.ic_prev, 0xFFFFFFFF, 0, RIPPLE);
                b.setPadding(Ui.dp(9), Ui.dp(9), Ui.dp(9), Ui.dp(9));
                slots[i] = b;
            }
            int bs = Ui.dp(40);
            bottom.addView(slots[0], Ui.lp(bs, bs, Ui.dp(-8), 0, Ui.dp(2), 0));
            bottom.addView(seek, Ui.lp(0, Ui.dp(48), 1));
            bottom.addView(slots[1], Ui.lp(bs, bs, Ui.dp(2), 0, 0, 0));
            bottom.addView(slots[2], Ui.lp(bs, bs));
            bottom.addView(slots[3], Ui.lp(bs, bs));
            col.addView(bottom, Ui.lp(Ui.MATCH, Ui.WRAP, 0, Ui.dp(10), 0, 0));
        }

        void release() {
            mc.unregisterCallback(cb);
            if (morph != null) {
                morph.cancel();
            }
        }

        void bind(Drawable smallIcon) {
            MediaMetadata md = mc.getMetadata();
            PlaybackState st = mc.getPlaybackState();
            if (md == null) {
                return;
            }
            String pkg = mc.getPackageName();
            boolean playing = st != null && st.getState() == PlaybackState.STATE_PLAYING;

            CharSequence t = md.getText(MediaMetadata.METADATA_KEY_TITLE);
            CharSequence a = md.getText(MediaMetadata.METADATA_KEY_ARTIST);
            if (TextUtils.isEmpty(a)) {
                a = md.getText(MediaMetadata.METADATA_KEY_ALBUM_ARTIST);
            }
            if (TextUtils.isEmpty(a)) {
                a = md.getText(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE);
            }
            title.setText(t != null ? t : "");
            artist.setText(a != null ? a : "");
            artist.setVisibility(TextUtils.isEmpty(a) ? GONE : VISIBLE);
            setContentDescription((t != null ? t : "") + (TextUtils.isEmpty(a) ? "" : ", " + a));

            // art and its colours
            Bitmap art = md.getBitmap(MediaMetadata.METADATA_KEY_ART);
            if (art == null) {
                art = md.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART);
            }
            if (art == null) {
                art = md.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON);
            }
            String key = art == null ? "none" : pkg + "\n" + t + "\n" + a + "\n"
                    + md.getText(MediaMetadata.METADATA_KEY_ALBUM) + "\n" + art.getWidth() + "x" + art.getHeight();
            if (!key.equals(artKey)) {
                artKey = key;
                if (art != null) {
                    art = MediaColors.trimBars(art);
                }
                if (art == null) {
                    col = MediaColors.system(c);
                } else {
                    col = COLOR_CACHE.get(key);
                    if (col == null) {
                        col = MediaColors.fromArt(art);
                        COLOR_CACHE.put(key, col);
                    }
                }
                bg.set(art, col);
            }

            title.setTextColor(col.text);
            artist.setTextColor(col.text2);
            if (smallIcon != null && isMask(smallIcon)) {
                appIcon.setImageDrawable(smallIcon);
                appIcon.setImageTintList(ColorStateList.valueOf(col.text));
                appIcon.setClipToOutline(false);
            } else {
                // ColorOS swaps notification icons for full-colour app icons: show those as they are.
                appIcon.setOutlineProvider(android.view.ViewOutlineProvider.BACKGROUND);
                appIcon.setBackground(Ui.oval(0));
                appIcon.setClipToOutline(true);
                Drawable d = null;
                try {
                    d = c.getPackageManager().getApplicationIcon(pkg);
                } catch (Throwable ignored) {
                }
                appIcon.setImageDrawable(d);
                appIcon.setImageTintList(null);
            }

            Object[] out = output(mc);
            chip.setBackground(Ui.ripple(col.button, 15, 0x22000000));
            chipIcon.setImageResource((Integer) out[0]);
            chipIcon.setImageTintList(ColorStateList.valueOf(col.onButton));
            chipText.setText((CharSequence) out[1]);
            chipText.setTextColor(col.onButton);
            chip.setContentDescription("Output: " + out[1]);

            playBg.setColor(col.button);
            play.setImageResource(playing ? R.drawable.ic_pause : R.drawable.ic_play);
            play.setImageTintList(ColorStateList.valueOf(col.onButton));
            play.setContentDescription(playing ? "Pause" : "Play");
            morphPlay(playing);

            bindActions(st);
            long dur = md.getLong(MediaMetadata.METADATA_KEY_DURATION);
            seek.bind(mc, st, dur, col);
        }

        /** Pause is a rounded square, play a rounder shape; the button morphs between them. */
        private void morphPlay(boolean playing) {
            float target = Ui.dp(playing ? 16 : 28);
            if (wasPlaying == null) {
                playBg.setCornerRadius(target);
            } else if (wasPlaying != playing) {
                if (morph != null) {
                    morph.cancel();
                }
                float from = Ui.dp(playing ? 28 : 16);
                morph = ValueAnimator.ofFloat(from, target);
                morph.setDuration(350);
                morph.setInterpolator(new PathInterpolator(0.3f, 0f, 0f, 1f));
                morph.addUpdateListener(v -> playBg.setCornerRadius((float) v.getAnimatedValue()));
                morph.start();
            }
            wasPlaying = playing;
        }

        private void bindActions(PlaybackState st) {
            long actions = st != null ? st.getActions() : 0;
            List<PlaybackState.CustomAction> custom = st != null ? st.getCustomActions() : new ArrayList<>();
            Iterator<PlaybackState.CustomAction> it = custom.iterator();
            Bundle extras = null;
            try {
                extras = mc.getExtras();
            } catch (Throwable ignored) {
            }
            boolean reservePrev = extras != null && extras.getBoolean(RESERVE_PREV);
            boolean reserveNext = extras != null && extras.getBoolean(RESERVE_NEXT);

            if ((actions & PlaybackState.ACTION_SKIP_TO_PREVIOUS) != 0) {
                setSlot(slots[0], c.getDrawable(R.drawable.ic_prev), "Previous", () -> mc.getTransportControls().skipToPrevious(), true);
            } else if (!reservePrev && it.hasNext()) {
                setCustom(slots[0], it.next(), true);
            } else {
                hideSlot(slots[0], true);
            }
            if ((actions & PlaybackState.ACTION_SKIP_TO_NEXT) != 0) {
                setSlot(slots[1], c.getDrawable(R.drawable.ic_next), "Next", () -> mc.getTransportControls().skipToNext(), true);
            } else if (!reserveNext && it.hasNext()) {
                setCustom(slots[1], it.next(), true);
            } else {
                hideSlot(slots[1], true);
            }
            for (int i = 2; i < 4; i++) {
                if (it.hasNext()) {
                    setCustom(slots[i], it.next(), false);
                } else {
                    hideSlot(slots[i], false);
                }
            }
        }

        private void setCustom(ImageView b, PlaybackState.CustomAction ca, boolean keepSpace) {
            Drawable d = actionIcon(mc.getPackageName(), ca.getIcon());
            if (d == null) {
                hideSlot(b, keepSpace);
                return;
            }
            setSlot(b, d, ca.getName(), () -> mc.getTransportControls().sendCustomAction(ca, null), keepSpace);
        }

        private void setSlot(ImageView b, Drawable d, CharSequence desc, Runnable r, boolean keepSpace) {
            b.setImageDrawable(d);
            b.setImageTintList(ColorStateList.valueOf(col.text));
            b.setContentDescription(desc);
            b.setOnClickListener(v -> {
                try {
                    r.run();
                } catch (Throwable t) {
                    Log.w(Shell.TAG, "media action", t);
                }
            });
            b.setVisibility(VISIBLE);
        }

        private void hideSlot(ImageView b, boolean keepSpace) {
            b.setOnClickListener(null);
            b.setVisibility(keepSpace ? INVISIBLE : GONE);
        }
    }
}
