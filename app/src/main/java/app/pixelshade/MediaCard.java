package app.pixelshade;

import android.animation.ValueAnimator;
import android.app.Notification;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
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
import android.os.SystemClock;
import android.provider.Settings;
import android.service.notification.StatusBarNotification;
import android.text.TextUtils;
import android.util.Log;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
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
 * Pixel-style media player carousel: compact in the collapsed shade (app icon, output chip,
 * title/artist, inline prev/play/next, slim progress bar), expanding smoothly into the full
 * squiggly seek bar + custom actions card when Quick Settings expands. Swipeable to dismiss,
 * with a long-press Hide / Settings overlay.
 */
final class MediaCard {
    private static final String RESERVE_PREV = "android.media.playback.ALWAYS_RESERVE_SPACE_FOR.ACTION_SKIP_TO_PREVIOUS";
    private static final String RESERVE_NEXT = "android.media.playback.ALWAYS_RESERVE_SPACE_FOR.ACTION_SKIP_TO_NEXT";
    private static final int RIPPLE = 0x33FFFFFF;
    private static final long UNPINNED_PAUSE_MS = 10 * 60_000L;

    private static final class Dismissed {
        final MediaSession.Token token;
        final String title;
        boolean wasPlaying;

        Dismissed(MediaSession.Token token, String title, boolean wasPlaying) {
            this.token = token;
            this.title = title;
            this.wasPlaying = wasPlaying;
        }
    }

    /** Sessions the user dismissed; cleared automatically when playback resumes or changes track. */
    private static final Map<String, Dismissed> DISMISSED = new HashMap<>();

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
    private final Set<String> activePackages = new HashSet<>();
    private final Map<String, Drawable> iconCache = new HashMap<>();
    private LinearLayout root;
    private MediaViews.Pager pager;
    private LinearLayout dots;
    private boolean locked;
    private float qsFraction;

    MediaCard(Shade shade, Context c, Pal p) {
        this.shade = shade;
        this.c = c;
        this.p = p;
    }

    static void clearDismissed(String pkg) {
        if (pkg == null) {
            DISMISSED.clear();
        } else {
            DISMISSED.remove(pkg);
        }
    }

    /** Packages with an active media session (even if dismissed), so media notifications never duplicate. */
    Set<String> packages() {
        return new HashSet<>(activePackages);
    }

    void setQsFraction(float f) {
        qsFraction = Math.max(0f, Math.min(1f, f));
        for (Player pl : players.values()) {
            pl.setExpanded(qsFraction);
        }
    }

    /** Sessions worth a player: playing ones first, then paused ones; honours Pin & Dismissed state. */
    private List<MediaController> sessions() {
        List<MediaController> playing = new ArrayList<>();
        List<MediaController> other = new ArrayList<>();
        activePackages.clear();
        SharedPreferences prefs = ShadeService.prefs(c);
        boolean pinMedia = prefs.getBoolean("pin_media", false);
        long nowRt = SystemClock.elapsedRealtime();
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
                CharSequence titleCs = md.getText(MediaMetadata.METADATA_KEY_TITLE);
                if (TextUtils.isEmpty(titleCs)) {
                    continue;
                }
                String title = titleCs.toString();
                String pkg = mc.getPackageName();
                if (!seen.add(pkg + "\n" + title)) {
                    continue;
                }
                activePackages.add(pkg);
                boolean isPlaying = s == PlaybackState.STATE_PLAYING;

                Dismissed d = DISMISSED.get(pkg);
                if (d != null) {
                    boolean newToken = !d.token.equals(mc.getSessionToken());
                    boolean resumed = !d.wasPlaying && isPlaying;
                    boolean newTrack = isPlaying && !title.equals(d.title);
                    if (newToken || resumed || newTrack) {
                        DISMISSED.remove(pkg);
                    } else {
                        if (!isPlaying) {
                            d.wasPlaying = false;
                        }
                        continue;
                    }
                }

                if (!isPlaying && !pinMedia && st.getLastPositionUpdateTime() > 0
                        && nowRt - st.getLastPositionUpdateTime() > UNPINNED_PAUSE_MS) {
                    continue;
                }
                (isPlaying ? playing : other).add(mc);
            }
        } catch (Throwable t) {
            Log.w(Shell.TAG, "media sessions unavailable", t);
        }
        playing.addAll(other);
        return playing;
    }

    /** Updates the players in place and returns the carousel, or null when nothing should show. */
    View update(boolean locked) {
        this.locked = locked;
        if (locked && !ShadeService.prefs(c).getBoolean("media_lockscreen", true)) {
            sessions(); // keep activePackages accurate so raw media notifs stay hidden
            release();
            return null;
        }
        List<MediaController> found = sessions();
        if (root == null) {
            root = Ui.column(c);
            root.setClipChildren(false);
            root.setClipToPadding(false);
            pager = new MediaViews.Pager(c);
            pager.listener = page -> updateDots();
            pager.onDismiss = this::dismissAt;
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
        for (Map.Entry<MediaSession.Token, MediaController> e : now.entrySet()) {
            if (!players.containsKey(e.getKey())) {
                Player pl = new Player(e.getValue());
                pl.setExpanded(qsFraction);
                players.put(e.getKey(), pl);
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

    private void dismissAt(int index) {
        if (pager == null || index < 0 || index >= pager.getChildCount()) {
            return;
        }
        Player pl = (Player) pager.getChildAt(index);
        dismissPlayer(pl);
    }

    private void dismissPlayer(Player pl) {
        MediaController mc = pl.mc;
        PlaybackState st = mc.getPlaybackState();
        MediaMetadata md = mc.getMetadata();
        boolean playing = st != null && st.getState() == PlaybackState.STATE_PLAYING;
        CharSequence t = md != null ? md.getText(MediaMetadata.METADATA_KEY_TITLE) : null;
        String pkg = mc.getPackageName();
        DISMISSED.put(pkg, new Dismissed(mc.getSessionToken(), t != null ? t.toString() : "", playing));
        if (!playing) {
            cancelMediaNotification(pkg);
        }
        Ui.haptic(pager, HapticFeedbackConstants.CONFIRM);
        shade.onMediaDismissed();
    }

    private void cancelMediaNotification(String pkg) {
        NotifService ns = NotifService.instance;
        if (ns == null) {
            return;
        }
        try {
            for (StatusBarNotification s : ns.getActiveNotifications()) {
                if (pkg.equals(s.getPackageName())
                        && s.getNotification().extras.containsKey(Notification.EXTRA_MEDIA_SESSION)
                        && s.isClearable()) {
                    ns.cancelNotification(s.getKey());
                }
            }
        } catch (Throwable ignored) {
        }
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

    private void openOutputSwitcher(String pkg) {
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
        private final LinearLayout mainCol;
        private final ImageView appIcon;
        private final LinearLayout chip;
        private final ImageView chipIcon;
        private final TextView chipText;
        private final TextView title;
        private final TextView artist;
        private final ImageView compactPrev;
        private final ImageView play;
        private final ImageView compactNext;
        private final GradientDrawable playBg = new GradientDrawable();
        private final MediaViews.MiniProgress miniProgress;
        private final LinearLayout bottom;
        private final ImageView[] slots = new ImageView[4];
        private final MediaViews.Seek seek;

        // Long-press inline guts overlay
        private final LinearLayout guts;
        private final TextView gutsTitle;
        private final TextView gutsHide;
        private final TextView gutsSettings;
        private final TextView gutsCancel;
        private boolean gutsOpen;

        private String artKey;
        private MediaColors col;
        private Boolean wasPlaying;
        private ValueAnimator morph;
        private float expFrac;
        private boolean hasPrev;
        private boolean hasNext;
        private boolean hasDuration;

        Player(MediaController mc) {
            super(c);
            this.mc = mc;
            mc.registerCallback(cb, h);
            Ui.roundClip(this, 26);
            setBackground(bg);
            setForeground(new RippleDrawable(ColorStateList.valueOf(RIPPLE), null, Ui.rect(0xFFFFFFFF, 26)));
            setClickable(true);
            setLongClickable(true);
            setOnClickListener(v -> {
                if (gutsOpen) {
                    return;
                }
                if (mc.getSessionActivity() != null) {
                    shade.closeThen(locked, () -> shade.sendIntent(mc.getSessionActivity()));
                }
            });
            setOnLongClickListener(v -> {
                Ui.haptic(this, HapticFeedbackConstants.LONG_PRESS);
                showGuts(!gutsOpen);
                return true;
            });

            mainCol = Ui.column(c);
            mainCol.setPadding(Ui.dp(16), Ui.dp(12), Ui.dp(14), Ui.dp(11));
            addView(mainCol, new LayoutParams(Ui.MATCH, Ui.WRAP));

            // top: app icon and output chip
            LinearLayout top = Ui.row(c);
            appIcon = new ImageView(c);
            appIcon.setScaleType(ImageView.ScaleType.FIT_CENTER);
            top.addView(appIcon, Ui.lp(Ui.dp(20), Ui.dp(20)));
            top.addView(new View(c), Ui.lp(0, 1, 1));
            chip = Ui.row(c);
            chip.setPadding(Ui.dp(10), 0, Ui.dp(11), 0);
            chip.setClickable(true);
            chipIcon = new ImageView(c);
            chip.addView(chipIcon, Ui.lp(Ui.dp(15), Ui.dp(15)));
            chipText = Ui.line(c, 12.5f, 0xFF000000, 500);
            chipText.setMaxWidth(Ui.dp(145));
            chip.addView(chipText, Ui.lp(Ui.WRAP, Ui.WRAP, Ui.dp(5), 0, 0, 0));
            chip.setOnClickListener(v -> {
                Ui.haptic(v, HapticFeedbackConstants.CLOCK_TICK);
                shade.closeThen(locked, () -> openOutputSwitcher(mc.getPackageName()));
            });
            top.addView(chip, Ui.lp(Ui.WRAP, Ui.dp(28)));
            mainCol.addView(top, Ui.lp(Ui.MATCH, Ui.dp(28)));

            // middle: title, artist + inline compact prev / play / compact next
            LinearLayout mid = Ui.row(c);
            LinearLayout text = Ui.column(c);
            title = Ui.line(c, 16, 0xFFFFFFFF, 500);
            text.addView(title);
            artist = Ui.line(c, 13.5f, 0xCCFFFFFF, 400);
            text.addView(artist, Ui.lp(Ui.WRAP, Ui.WRAP, 0, Ui.dp(3), 0, 0));
            mid.addView(text, Ui.lp(0, Ui.WRAP, 1));

            compactPrev = Ui.iconButton(c, R.drawable.ic_prev, 0xFFFFFFFF, 0, RIPPLE);
            compactPrev.setPadding(Ui.dp(8), Ui.dp(8), Ui.dp(8), Ui.dp(8));
            mid.addView(compactPrev, Ui.lp(Ui.dp(36), Ui.dp(36), Ui.dp(6), 0, Ui.dp(2), 0));

            play = new ImageView(c);
            play.setPadding(Ui.dp(12), Ui.dp(12), Ui.dp(12), Ui.dp(12));
            play.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33000000), playBg, null));
            play.setClickable(true);
            play.setOnClickListener(v -> {
                PlaybackState st = mc.getPlaybackState();
                boolean nowPlaying = st != null && st.getState() == PlaybackState.STATE_PLAYING;
                Ui.haptic(v, nowPlaying ? HapticFeedbackConstants.TOGGLE_OFF : HapticFeedbackConstants.TOGGLE_ON);
                if (nowPlaying) {
                    mc.getTransportControls().pause();
                } else {
                    mc.getTransportControls().play();
                }
            });
            mid.addView(play, Ui.lp(Ui.dp(46), Ui.dp(46), Ui.dp(4), 0, Ui.dp(2), 0));

            compactNext = Ui.iconButton(c, R.drawable.ic_next, 0xFFFFFFFF, 0, RIPPLE);
            compactNext.setPadding(Ui.dp(8), Ui.dp(8), Ui.dp(8), Ui.dp(8));
            mid.addView(compactNext, Ui.lp(Ui.dp(36), Ui.dp(36), Ui.dp(2), 0, 0, 0));

            mainCol.addView(mid, Ui.lp(Ui.MATCH, Ui.WRAP, 0, Ui.dp(10), 0, 0));

            // compact slim progress bar
            miniProgress = new MediaViews.MiniProgress(c);
            mainCol.addView(miniProgress, Ui.lp(Ui.MATCH, Ui.dp(3), 0, Ui.dp(9), 0, 0));

            // expanded bottom: previous, squiggly seek bar, next and up to two custom actions
            bottom = Ui.row(c);
            bottom.setGravity(Gravity.TOP);
            seek = new MediaViews.Seek(c);
            for (int i = 0; i < slots.length; i++) {
                ImageView b = Ui.iconButton(c, R.drawable.ic_prev, 0xFFFFFFFF, 0, RIPPLE);
                b.setPadding(Ui.dp(9), Ui.dp(9), Ui.dp(9), Ui.dp(9));
                slots[i] = b;
            }
            int bs = Ui.dp(40);
            bottom.addView(slots[0], Ui.lp(bs, bs, Ui.dp(-6), 0, Ui.dp(2), 0));
            bottom.addView(seek, Ui.lp(0, Ui.dp(48), 1));
            bottom.addView(slots[1], Ui.lp(bs, bs, Ui.dp(2), 0, 0, 0));
            bottom.addView(slots[2], Ui.lp(bs, bs));
            bottom.addView(slots[3], Ui.lp(bs, bs));
            mainCol.addView(bottom, Ui.lp(Ui.MATCH, 0, 0, 0, 0, 0));

            // long-press inline guts overlay (Hide / Settings / Cancel)
            guts = Ui.column(c);
            guts.setGravity(Gravity.CENTER_VERTICAL);
            guts.setPadding(Ui.dp(18), Ui.dp(14), Ui.dp(18), Ui.dp(14));
            guts.setClickable(true);
            guts.setVisibility(GONE);
            gutsTitle = Ui.line(c, 15, 0xFFFFFFFF, 500);
            guts.addView(gutsTitle);
            TextView gutsSub = Ui.text(c, 12.5f, 0xCCFFFFFF, 400);
            gutsSub.setText("Swipe away anytime, or manage Pin media player in settings.");
            guts.addView(gutsSub, Ui.lp(Ui.MATCH, Ui.WRAP, 0, Ui.dp(3), 0, Ui.dp(12)));
            LinearLayout gutsBtns = Ui.row(c);
            gutsBtns.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
            gutsSettings = gutsPill("Settings", false);
            gutsSettings.setOnClickListener(v -> {
                showGuts(false);
                shade.startUnlocked(new Intent(c, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            });
            gutsCancel = gutsPill("Cancel", false);
            gutsCancel.setOnClickListener(v -> showGuts(false));
            gutsHide = gutsPill("Hide", true);
            gutsHide.setOnClickListener(v -> dismissPlayer(this));
            gutsBtns.addView(gutsSettings, Ui.lp(Ui.WRAP, Ui.WRAP, 0, 0, Ui.dp(8), 0));
            gutsBtns.addView(gutsCancel, Ui.lp(Ui.WRAP, Ui.WRAP, 0, 0, Ui.dp(8), 0));
            gutsBtns.addView(gutsHide);
            guts.addView(gutsBtns);
            addView(guts, new LayoutParams(Ui.MATCH, Ui.MATCH));

            setExpanded(0f);
        }

        private TextView gutsPill(String label, boolean primary) {
            TextView tv = Ui.line(c, 13, primary ? 0xFF1A1A1A : 0xFFFFFFFF, 500);
            tv.setText(label);
            tv.setPadding(Ui.dp(14), Ui.dp(7), Ui.dp(14), Ui.dp(7));
            tv.setClickable(true);
            return tv;
        }

        private void showGuts(boolean show) {
            gutsOpen = show;
            if (show) {
                guts.setVisibility(VISIBLE);
                guts.setAlpha(0f);
                guts.animate().alpha(1f).setDuration(160).start();
            } else {
                guts.animate().alpha(0f).setDuration(140).withEndAction(() -> guts.setVisibility(GONE)).start();
            }
        }

        void setExpanded(float f) {
            expFrac = Math.max(0f, Math.min(1f, f));
            // Compact inline controls smoothly fade out and collapse as full QS opens
            float compactA = Math.max(0f, 1f - expFrac * 2.2f);
            boolean showCompact = compactA > 0.01f;
            compactPrev.setAlpha(compactA);
            compactNext.setAlpha(compactA);
            compactPrev.setVisibility(showCompact && hasPrev ? VISIBLE : GONE);
            compactNext.setVisibility(showCompact && hasNext ? VISIBLE : GONE);

            // Play button grows smoothly from 46dp (compact) to 54dp (expanded)
            int playSz = Ui.dp(46f + 8f * expFrac);
            int playPad = Ui.dp(12f + 3f * expFrac);
            LinearLayout.LayoutParams plp = (LinearLayout.LayoutParams) play.getLayoutParams();
            if (plp.width != playSz) {
                plp.width = playSz;
                plp.height = playSz;
                plp.leftMargin = Ui.dp(4f + 8f * expFrac);
                play.setLayoutParams(plp);
                play.setPadding(playPad, playPad, playPad, playPad);
            }

            // Mini progress collapses out as the full seek bar unfolds
            float miniA = Math.max(0f, 1f - expFrac * 2f);
            LinearLayout.LayoutParams mlp = (LinearLayout.LayoutParams) miniProgress.getLayoutParams();
            int miniTop = Math.round(Ui.dp(9) * miniA);
            int miniH = Math.round(Ui.dp(3) * miniA);
            miniProgress.setAlpha(miniA);
            miniProgress.setVisibility(hasDuration && miniA > 0.02f ? VISIBLE : GONE);
            if (mlp.height != miniH || mlp.topMargin != miniTop) {
                mlp.height = Math.max(1, miniH);
                mlp.topMargin = miniTop;
                miniProgress.setLayoutParams(mlp);
            }

            // Full seek bar + custom actions row unfolds smoothly
            LinearLayout.LayoutParams blp = (LinearLayout.LayoutParams) bottom.getLayoutParams();
            int botH = Math.round(Ui.dp(48) * expFrac);
            int botTop = Math.round(Ui.dp(10) * expFrac);
            bottom.setVisibility(expFrac > 0.02f ? VISIBLE : GONE);
            bottom.setAlpha(Math.max(0f, (expFrac - 0.15f) / 0.85f));
            if (blp.height != botH || blp.topMargin != botTop) {
                blp.height = botH;
                blp.topMargin = botTop;
                bottom.setLayoutParams(blp);
            }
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
            if (smallIcon != null && Ui.isMask(smallIcon)) {
                appIcon.setImageDrawable(smallIcon);
                appIcon.setImageTintList(ColorStateList.valueOf(col.text));
                appIcon.setClipToOutline(false);
            } else {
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
            chip.setBackground(Ui.ripple(col.button, 14, 0x22000000));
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

            guts.setBackgroundColor(Ui.alpha(col.bgStart, 0.96f));
            gutsTitle.setText("Hide " + shade.appName(pkg) + "?");
            gutsTitle.setTextColor(col.text);
            gutsHide.setTextColor(col.onButton);
            gutsHide.setBackground(Ui.ripple(col.button, 18, 0x22000000));
            gutsSettings.setTextColor(col.text);
            gutsSettings.setBackground(Ui.ripple(Ui.alpha(col.text, 0.14f), 18, RIPPLE));
            gutsCancel.setTextColor(col.text);
            gutsCancel.setBackground(Ui.ripple(Ui.alpha(col.text, 0.14f), 18, RIPPLE));

            bindActions(st);
            long dur = md.getLong(MediaMetadata.METADATA_KEY_DURATION);
            hasDuration = dur > 0;
            seek.bind(mc, st, dur, col);
            miniProgress.bind(st, dur, col);
            setExpanded(expFrac);
        }

        private void morphPlay(boolean playing) {
            float target = Ui.dp(playing ? 14 : 26);
            if (wasPlaying == null) {
                playBg.setCornerRadius(target);
            } else if (wasPlaying != playing) {
                if (morph != null) {
                    morph.cancel();
                }
                float from = Ui.dp(playing ? 26 : 14);
                morph = ValueAnimator.ofFloat(from, target);
                morph.setDuration(300);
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

            hasPrev = false;
            hasNext = false;

            if ((actions & PlaybackState.ACTION_SKIP_TO_PREVIOUS) != 0) {
                Drawable d = c.getDrawable(R.drawable.ic_prev);
                Runnable r = () -> mc.getTransportControls().skipToPrevious();
                setSlot(slots[0], d, "Previous", r, true);
                setSlot(compactPrev, d, "Previous", r, false);
                hasPrev = true;
            } else if (!reservePrev && it.hasNext()) {
                PlaybackState.CustomAction ca = it.next();
                if (setCustom(slots[0], ca, true)) {
                    setCustom(compactPrev, ca, false);
                    hasPrev = true;
                }
            } else {
                hideSlot(slots[0], true);
                hideSlot(compactPrev, false);
            }

            if ((actions & PlaybackState.ACTION_SKIP_TO_NEXT) != 0) {
                Drawable d = c.getDrawable(R.drawable.ic_next);
                Runnable r = () -> mc.getTransportControls().skipToNext();
                setSlot(slots[1], d, "Next", r, true);
                setSlot(compactNext, d, "Next", r, false);
                hasNext = true;
            } else if (!reserveNext && it.hasNext()) {
                PlaybackState.CustomAction ca = it.next();
                if (setCustom(slots[1], ca, true)) {
                    setCustom(compactNext, ca, false);
                    hasNext = true;
                }
            } else {
                hideSlot(slots[1], true);
                hideSlot(compactNext, false);
            }

            for (int i = 2; i < 4; i++) {
                if (it.hasNext()) {
                    setCustom(slots[i], it.next(), false);
                } else {
                    hideSlot(slots[i], false);
                }
            }
        }

        private boolean setCustom(ImageView b, PlaybackState.CustomAction ca, boolean keepSpace) {
            Drawable d = actionIcon(mc.getPackageName(), ca.getIcon());
            if (d == null) {
                hideSlot(b, keepSpace);
                return false;
            }
            setSlot(b, d, ca.getName(), () -> mc.getTransportControls().sendCustomAction(ca, null), keepSpace);
            return true;
        }

        private void setSlot(ImageView b, Drawable d, CharSequence desc, Runnable r, boolean keepSpace) {
            b.setImageDrawable(d);
            b.setImageTintList(ColorStateList.valueOf(col.text));
            b.setContentDescription(desc);
            b.setOnClickListener(v -> {
                Ui.haptic(v, HapticFeedbackConstants.CLOCK_TICK);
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
