package app.pixelshade;

import android.accessibilityservice.AccessibilityService;
import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Insets;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.os.BatteryManager;
import android.os.Handler;
import android.os.Looper;
import android.provider.AlarmClock;
import android.provider.Settings;
import android.text.format.DateFormat;
import android.transition.AutoTransition;
import android.transition.TransitionManager;
import android.util.Log;
import android.util.TypedValue;
import android.view.ContextThemeWrapper;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.WindowMetrics;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.PathInterpolator;
import android.view.inputmethod.InputMethodManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextClock;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** The pull-down panel: a touch strip over the status bar plus the panel window itself. */
final class Shade {
    private final ShadeService svc;
    private final Context ctx;
    private final WindowManager wm;
    private final Handler h = new Handler(Looper.getMainLooper());
    final Tiles tiles;
    private final int slop;

    private View strip;
    private WindowManager.LayoutParams stripLp;
    private boolean stripAdded;

    private Panel panel;
    private WindowManager.LayoutParams panelLp;
    private float expansion;
    private float qsFraction;
    private ValueAnimator anim;
    private ValueAnimator qsAnim;
    private boolean locked;
    private Pal pal;
    private NotifViews notifViews;
    private MediaCard media;
    private String lastNotifSignature;

    // panel parts
    private LinearLayout content;
    private View headerRow;
    private TextClock clock;
    private TextView battery;
    private ImageView lockIcon;
    private FrameLayout sliderWrap;
    private Widgets.Slider slider;
    private Widgets.TilePager pager;
    private final List<Widgets.TileView> tileViews = new ArrayList<>();
    private LinearLayout qsFooter;
    private LinearLayout dots;
    private FrameLayout mediaHolder;
    private ScrollView scroll;
    private LinearLayout scrollBody;
    private LinearLayout notifList;

    private final Runnable tileTick = new Runnable() {
        @Override
        public void run() {
            refreshTiles();
            h.postDelayed(this, 1500);
        }
    };

    /** Keeps the slider on the real brightness while the panel is open (auto brightness moves it). */
    private final Runnable brightnessTick = new Runnable() {
        @Override
        public void run() {
            if (slider != null && !slider.dragging) {
                slider.setPos(tiles.brightness());
            }
            h.postDelayed(this, 500);
        }
    };

    private final BroadcastReceiver screen = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            String a = i.getAction();
            if (Intent.ACTION_SCREEN_OFF.equals(a)) {
                closeNow();
            } else if (Intent.ACTION_USER_PRESENT.equals(a) && panel != null) {
                locked = false;
                updateLockIcon();
                refreshNotifications();
            }
            h.postDelayed(Shade.this::updateStrip, 300);
        }
    };

    Shade(ShadeService svc) {
        this.svc = svc;
        this.ctx = new ContextThemeWrapper(svc, android.R.style.Theme_DeviceDefault_DayNight);
        this.wm = svc.getSystemService(WindowManager.class);
        this.tiles = new Tiles(svc);
        this.slop = ViewConfiguration.get(svc).getScaledTouchSlop();
        tiles.onChange = this::bindTiles;
    }

    void start() {
        IntentFilter f = new IntentFilter();
        f.addAction(Intent.ACTION_SCREEN_OFF);
        f.addAction(Intent.ACTION_SCREEN_ON);
        f.addAction(Intent.ACTION_USER_PRESENT);
        svc.registerReceiver(screen, f, Context.RECEIVER_EXPORTED);
        NotifService.onChange = () -> {
            if (panel != null) {
                refreshMedia();
                refreshNotifications();
            }
        };
        addStrip();
    }

    void destroy() {
        closeNow();
        try {
            svc.unregisterReceiver(screen);
        } catch (Throwable ignored) {
        }
        if (stripAdded) {
            try {
                wm.removeView(strip);
            } catch (Throwable ignored) {
            }
            stripAdded = false;
        }
        NotifService.onChange = null;
    }

    // ---- geometry ----------------------------------------------------------------------------

    private int statusBarHeight() {
        try {
            WindowMetrics m = wm.getCurrentWindowMetrics();
            Insets in = m.getWindowInsets().getInsetsIgnoringVisibility(WindowInsets.Type.statusBars());
            if (in.top > 0) {
                return in.top;
            }
        } catch (Throwable ignored) {
        }
        int id = svc.getResources().getIdentifier("status_bar_height", "dimen", "android");
        return id > 0 ? svc.getResources().getDimensionPixelSize(id) : Ui.dp(28);
    }

    private Rect panelBounds() {
        WindowMetrics m = wm.getCurrentWindowMetrics();
        Rect b = new Rect(m.getBounds());
        if (locked) {
            // The lock screen hides the nav bar, so cover the whole screen.
            return b;
        }
        Insets nav = m.getWindowInsets().getInsetsIgnoringVisibility(WindowInsets.Type.navigationBars());
        b.left += nav.left;
        b.right -= nav.right;
        b.bottom -= nav.bottom;
        return b;
    }

    // ---- strip -------------------------------------------------------------------------------

    private void addStrip() {
        strip = new View(svc);
        strip.setOnTouchListener((v, e) -> {
            onStripTouch(e);
            return true;
        });
        strip.setOnApplyWindowInsetsListener((v, insets) -> {
            Log.d(Shell.TAG, "strip insets: statusBars visible=" + insets.isVisible(WindowInsets.Type.statusBars()));
            return insets;
        });
        stripLp = new WindowManager.LayoutParams(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT);
        stripLp.gravity = Gravity.TOP | Gravity.LEFT;
        stripLp.width = WindowManager.LayoutParams.MATCH_PARENT;
        stripLp.height = statusBarHeight();
        stripLp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        stripLp.setFitInsetsTypes(0);
        stripLp.setTitle("PixelShadeStrip");
        try {
            wm.addView(strip, stripLp);
            stripAdded = true;
        } catch (Throwable t) {
            Log.w(Shell.TAG, "strip add failed", t);
        }
        updateStrip();
    }

    void updateStrip() {
        if (!stripAdded) {
            return;
        }
        boolean lockedNow = UnlockActivity.locked(svc);
        boolean allowedOnLock = Settings.System.getInt(svc.getContentResolver(),
                "oplus_customize_status_bar_enable_when_lock", 1) == 1;
        int hgt = statusBarHeight();
        if (lockedNow) {
            hgt = hgt * 2 + Ui.dp(24);
        }
        boolean show = !lockedNow || allowedOnLock;
        strip.setVisibility(show ? View.VISIBLE : View.GONE);
        if (stripLp.height != hgt) {
            stripLp.height = hgt;
            try {
                wm.updateViewLayout(strip, stripLp);
            } catch (Throwable ignored) {
            }
        }
    }

    private float downY;
    private boolean tracking;
    private boolean twoFinger;
    private VelocityTracker vt;

    private void onStripTouch(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downY = e.getRawY();
                tracking = false;
                twoFinger = false;
                if (vt != null) {
                    vt.recycle();
                }
                vt = VelocityTracker.obtain();
                vt.addMovement(e);
                break;
            case MotionEvent.ACTION_POINTER_DOWN:
                twoFinger = true;
                break;
            case MotionEvent.ACTION_MOVE: {
                vt.addMovement(e);
                float dy = e.getRawY() - downY;
                if (!tracking && dy > slop) {
                    tracking = true;
                    showPanel(twoFinger);
                }
                if (tracking && panel != null) {
                    setExpansion(Math.max(0f, Math.min(1f, (dy - slop) / openDistance())));
                }
                break;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (tracking && panel != null) {
                    vt.computeCurrentVelocity(1000);
                    float v = vt.getYVelocity();
                    // ColorOS's own system gesture listener steals swipes from the top edge (we get CANCEL).
                    // A swipe that got that far was a pull-down, so finish opening.
                    if (e.getActionMasked() == MotionEvent.ACTION_CANCEL || v > 600 || (expansion > 0.3f && v > -600)) {
                        animateTo(1f, null);
                    } else {
                        animateTo(0f, this::removePanel);
                    }
                }
                tracking = false;
                makeInteractive();
                break;
            default:
                break;
        }
    }

    private float openDistance() {
        return Ui.dp(260);
    }

    // ---- panel lifecycle ----------------------------------------------------------------------

    /** Opens the panel with an animation, for example from a launcher gesture. */
    void openFully(boolean qs) {
        showPanel(qs);
        makeInteractive();
        animateTo(1f, null);
    }

    private void showPanel(boolean qs) {
        if (panel != null) {
            return;
        }
        // (collapsing the ColorOS shade here cancels the finger gesture, so it is not done)
        locked = UnlockActivity.locked(svc);
        pal = new Pal(ctx);
        notifViews = new NotifViews(this, ctx, pal);
        media = new MediaCard(this, ctx, pal);
        tiles.reload();
        tiles.refresh();
        build();
        Rect b = panelBounds();
        panelLp = new WindowManager.LayoutParams(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
                        | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                PixelFormat.TRANSLUCENT);
        panelLp.gravity = Gravity.TOP | Gravity.LEFT;
        panelLp.x = b.left;
        panelLp.y = 0;
        panelLp.width = b.width();
        panelLp.height = b.height();
        panelLp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        panelLp.setFitInsetsTypes(0);
        panelLp.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE;
        panelLp.setTitle("PixelShade");
        expansion = 0f;
        setExpansion(0f);
        setQsFraction(qs ? 1f : 0f);
        try {
            wm.addView(panel, panelLp);
        } catch (Throwable t) {
            Log.w(Shell.TAG, "panel add failed", t);
            panel = null;
            return;
        }
        updateStrip();
        h.removeCallbacks(tileTick);
        h.postDelayed(tileTick, 1500);
        h.removeCallbacks(brightnessTick);
        h.postDelayed(brightnessTick, 500);
    }

    private void removePanel() {
        Widgets.SwipeCard.closeOpenTray();
        lastNotifSignature = null;
        h.removeCallbacks(tileTick);
        h.removeCallbacks(brightnessTick);
        if (anim != null) {
            anim.cancel();
        }
        if (media != null) {
            media.release();
        }
        if (panel != null) {
            try {
                ctx.getSystemService(InputMethodManager.class).hideSoftInputFromWindow(panel.getWindowToken(), 0);
                wm.removeViewImmediate(panel);
            } catch (Throwable ignored) {
            }
            panel = null;
        }
        updateStrip();
    }

    /** The panel is added untouchable so the pull-down gesture is not interrupted; then it takes input. */
    private void makeInteractive() {
        if (panel == null || panelLp == null) {
            return;
        }
        int f = panelLp.flags & ~(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE);
        if (f != panelLp.flags) {
            panelLp.flags = f;
            try {
                wm.updateViewLayout(panel, panelLp);
            } catch (Throwable ignored) {
            }
        }
    }

    boolean isOpen() {
        return panel != null;
    }

    void close() {
        if (panel != null) {
            animateTo(0f, this::removePanel);
        }
    }

    void closeNow() {
        removePanel();
    }

    private void setExpansion(float f) {
        expansion = f;
        if (panel == null) {
            return;
        }
        panel.scrimAlpha(f);
        panel.blur(f);
        float e = new DecelerateInterpolator(1.4f).getInterpolation(f);
        content.setTranslationY(-(1f - e) * Ui.dp(140));
        content.setAlpha(Math.min(1f, f * 1.6f));
    }

    private void animateTo(float target, Runnable end) {
        if (anim != null) {
            anim.cancel();
        }
        anim = ValueAnimator.ofFloat(expansion, target);
        anim.setDuration(Math.round(320 * Math.abs(target - expansion)) + 60);
        anim.setInterpolator(new PathInterpolator(0.2f, 0f, 0f, 1f));
        anim.addUpdateListener(a -> setExpansion((float) a.getAnimatedValue()));
        anim.addListener(new AnimatorListenerAdapter() {
            boolean cancelled;

            @Override
            public void onAnimationCancel(Animator animation) {
                cancelled = true;
            }

            @Override
            public void onAnimationEnd(Animator animation) {
                if (!cancelled && end != null) {
                    end.run();
                }
            }
        });
        anim.start();
    }

    // ---- quick settings expansion ------------------------------------------------------------

    private void setQsFraction(float f) {
        qsFraction = Math.max(0f, Math.min(1f, f));
        if (pager == null) {
            return;
        }
        if (qsFraction > 0.01f && scroll != null && scroll.getScrollY() > 0) {
            scroll.scrollTo(0, 0);
        }
        // Brightness slider: hidden on first swipe (real Pixel), smoothly unfolds in Full QS.
        if (sliderWrap != null) {
            LinearLayout.LayoutParams slp = (LinearLayout.LayoutParams) sliderWrap.getLayoutParams();
            int sh = Math.round(Ui.dp(48) * qsFraction);
            int sb = Math.round(Ui.dp(12) * qsFraction);
            sliderWrap.setVisibility(qsFraction > 0.02f ? View.VISIBLE : View.GONE);
            sliderWrap.setAlpha(Math.max(0f, (qsFraction - 0.1f) / 0.9f));
            if (slp.height != sh || slp.bottomMargin != sb) {
                slp.height = sh;
                slp.bottomMargin = sb;
                sliderWrap.setLayoutParams(slp);
            }
        }
        pager.setRows(2f + 2f * qsFraction);
        pager.pagingEnabled = qsFraction >= 1f;
        if (qsFraction < 1f && pager.page() != 0) {
            pager.setPage(0, false);
        }
        if (qsFooter != null) {
            LinearLayout.LayoutParams flp = (LinearLayout.LayoutParams) qsFooter.getLayoutParams();
            int fh = Math.round(Ui.dp(48) * qsFraction);
            int ft = Math.round(Ui.dp(14) * qsFraction);
            qsFooter.setVisibility(qsFraction > 0.02f ? View.VISIBLE : View.GONE);
            qsFooter.setAlpha(qsFraction);
            if (flp.height != fh || flp.topMargin != ft) {
                flp.height = fh;
                flp.topMargin = ft;
                qsFooter.setLayoutParams(flp);
            }
        }
        if (media != null) {
            media.setQsFraction(qsFraction);
        }
        if (notifList != null) {
            notifList.setAlpha(Math.max(0f, 1f - qsFraction * 1.4f));
            notifList.setVisibility(qsFraction >= 0.99f ? View.GONE : View.VISIBLE);
        }
        clock.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f + 31f * qsFraction);
    }

    private void animateQs(float target) {
        if (qsAnim != null) {
            qsAnim.cancel();
        }
        if (panel != null && Math.abs(target - qsFraction) > 0.15f) {
            Ui.haptic(panel, HapticFeedbackConstants.CLOCK_TICK);
        }
        qsAnim = ValueAnimator.ofFloat(qsFraction, target);
        qsAnim.setDuration(Math.round(300 * Math.abs(target - qsFraction)) + 60);
        qsAnim.setInterpolator(new PathInterpolator(0.2f, 0f, 0f, 1f));
        qsAnim.addUpdateListener(a -> setQsFraction((float) a.getAnimatedValue()));
        qsAnim.start();
    }

    // ---- building ----------------------------------------------------------------------------

    private void build() {
        panel = new Panel(ctx);
        content = Ui.column(ctx);
        content.setPadding(0, statusBarHeight() + Ui.dp(6), 0, 0);
        panel.addView(content, new FrameLayout.LayoutParams(Ui.MATCH, Ui.MATCH));

        headerRow = header();
        content.addView(headerRow, Ui.lp(Ui.MATCH, Ui.WRAP, Ui.dp(24), 0, Ui.dp(20), Ui.dp(12)));

        // Unified scroll container: QS tiles + media player + notifications scroll together smoothly
        // under the pinned compact header, so QS and media get out of the way when reading notifications.
        scroll = new ScrollView(ctx);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        scrollBody = Ui.column(ctx);
        scrollBody.setClipChildren(false);
        scrollBody.setClipToPadding(false);

        LinearLayout qs = Ui.column(ctx);
        qs.setClipChildren(true);
        qs.setClipToPadding(true);
        sliderWrap = new FrameLayout(ctx);
        slider = new Widgets.Slider(ctx, pal);
        slider.setPos(tiles.brightness());
        slider.listener = (pos, done) -> tiles.setBrightness(pos, done);
        sliderWrap.addView(slider, new FrameLayout.LayoutParams(Ui.MATCH, Ui.dp(48)));
        qs.addView(sliderWrap, Ui.lp(Ui.MATCH, 0));

        pager = new Widgets.TilePager(ctx);
        tileViews.clear();
        for (Tiles.Tile t : tiles.list) {
            Widgets.TileView tv = new Widgets.TileView(ctx, pal);
            tv.bind(t);
            tv.setOnClickListener(v -> onTileClick(v, t));
            tv.setOnLongClickListener(v -> {
                Ui.haptic(v, HapticFeedbackConstants.LONG_PRESS);
                Intent i = Tiles.settingsIntent(t);
                if (i != null) {
                    startUnlocked(i);
                }
                return true;
            });
            tv.chevron.setOnClickListener(v -> {
                Ui.haptic(v, HapticFeedbackConstants.CLOCK_TICK);
                Intent i = Tiles.settingsIntent(t);
                if (i != null) {
                    startUnlocked(i);
                }
            });
            tileViews.add(tv);
            pager.addView(tv);
        }
        pager.onPageChanged = this::updateDots;
        qs.addView(pager, Ui.lp(Ui.MATCH, Ui.WRAP));

        qsFooter = Ui.row(ctx);
        dots = Ui.row(ctx);
        dots.setGravity(Gravity.CENTER);
        qsFooter.addView(dots, Ui.lp(0, Ui.WRAP, 1));
        ImageView settings = Ui.iconButton(ctx, R.drawable.ic_settings, pal.onScrim, pal.tileOff, pal.ripple);
        settings.setContentDescription("Settings");
        settings.setOnClickListener(v -> {
            Ui.haptic(v, HapticFeedbackConstants.CLOCK_TICK);
            startUnlocked(new Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        });
        ImageView power = Ui.iconButton(ctx, R.drawable.ic_power, pal.onScrim, pal.tileOff, pal.ripple);
        power.setContentDescription("Power menu");
        power.setOnClickListener(v -> {
            Ui.haptic(v, HapticFeedbackConstants.CLOCK_TICK);
            closeNow();
            try {
                svc.startActivity(new Intent("app.pixelpower.SHOW")
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), NotifViews.balOptions());
            } catch (Throwable t) {
                Log.w(Shell.TAG, "pixelpower.SHOW", t);
                svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_POWER_DIALOG);
            }
        });
        ImageView edit = Ui.iconButton(ctx, R.drawable.ic_edit, pal.onScrim, pal.tileOff, pal.ripple);
        edit.setContentDescription("Edit tiles");
        edit.setOnClickListener(v -> {
            Ui.haptic(v, HapticFeedbackConstants.CLOCK_TICK);
            startUnlocked(new Intent(svc, EditTilesActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        });
        qsFooter.addView(edit, Ui.lp(Ui.dp(48), Ui.dp(48), 0, 0, Ui.dp(10), 0));
        qsFooter.addView(settings, Ui.lp(Ui.dp(48), Ui.dp(48), 0, 0, Ui.dp(10), 0));
        qsFooter.addView(power, Ui.lp(Ui.dp(48), Ui.dp(48)));
        qs.addView(qsFooter, Ui.lp(Ui.MATCH, 0));
        updateDots();

        scrollBody.addView(qs, Ui.lp(Ui.MATCH, Ui.WRAP, Ui.dp(16), 0, Ui.dp(16), 0));

        mediaHolder = new FrameLayout(ctx);
        mediaHolder.setClipChildren(false);
        mediaHolder.setClipToPadding(false);
        scrollBody.addView(mediaHolder, Ui.lp(Ui.MATCH, Ui.WRAP, Ui.dp(16), 0, Ui.dp(16), 0));

        notifList = Ui.column(ctx);
        notifList.setClipChildren(false);
        notifList.setClipToPadding(false);
        notifList.setBackground(Ui.rect(pal.notifSheet, 32, 0));
        notifList.setPadding(Ui.dp(16), Ui.dp(16), Ui.dp(16), Ui.dp(36));
        notifList.setOnClickListener(v -> close());
        LinearLayout.LayoutParams notifLp = Ui.lp(Ui.MATCH, Ui.WRAP, 1);
        notifLp.topMargin = Ui.dp(14);
        scrollBody.addView(notifList, notifLp);

        scroll.addView(scrollBody, new FrameLayout.LayoutParams(Ui.MATCH, Ui.WRAP));
        content.addView(scroll, Ui.lp(Ui.MATCH, 0, 1));

        refreshMedia();
        refreshNotifications(false);
    }

    private View header() {
        LinearLayout row = Ui.row(ctx);
        row.setGravity(Gravity.BOTTOM);
        clock = new TextClock(ctx);
        clock.setFormat12Hour("h:mm");
        clock.setFormat24Hour("HH:mm");
        clock.setTextColor(pal.onScrim);
        clock.setTypeface(Ui.font(400));
        clock.setIncludeFontPadding(false);
        clock.setTextSize(15);
        clock.setOnClickListener(v -> startUnlocked(new Intent(AlarmClock.ACTION_SHOW_ALARMS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)));
        row.addView(clock);
        TextClock date = new TextClock(ctx);
        String pattern = DateFormat.getBestDateTimePattern(Locale.getDefault(), "EEEMMMd");
        date.setFormat12Hour(pattern);
        date.setFormat24Hour(pattern);
        date.setTextColor(pal.onScrimVariant);
        date.setTypeface(Ui.font(400));
        date.setIncludeFontPadding(false);
        date.setTextSize(14);
        LinearLayout.LayoutParams dl = Ui.lp(0, Ui.WRAP, 1);
        dl.leftMargin = Ui.dp(10);
        dl.bottomMargin = Ui.dp(1);
        row.addView(date, dl);
        lockIcon = Ui.icon(ctx, R.drawable.ic_lock, pal.onScrimVariant);
        row.addView(lockIcon, Ui.lp(Ui.dp(16), Ui.dp(16), 0, 0, Ui.dp(8), Ui.dp(1)));
        updateLockIcon();
        battery = Ui.line(ctx, 14, pal.onScrim, 500);
        Intent bi = svc.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (bi != null) {
            int lvl = bi.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
            int scale = bi.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
            int status = bi.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
            boolean charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL;
            battery.setText(Math.round(lvl * 100f / scale) + "%" + (charging ? " ⚡" : ""));
        }
        row.addView(battery, Ui.lp(Ui.WRAP, Ui.WRAP, 0, 0, 0, Ui.dp(1)));
        return row;
    }

    private void updateLockIcon() {
        if (lockIcon != null) {
            lockIcon.setVisibility(locked ? View.VISIBLE : View.GONE);
        }
    }

    private void updateDots() {
        if (dots == null || pager == null) {
            return;
        }
        dots.removeAllViews();
        int n = pager.pages();
        if (n < 2) {
            return;
        }
        for (int i = 0; i < n; i++) {
            View d = new View(ctx);
            boolean cur = i == pager.page();
            d.setBackground(Ui.rect(cur ? pal.accent : Ui.alpha(pal.onScrimVariant, 0.4f), 4));
            dots.addView(d, Ui.lp(Ui.dp(cur ? 16 : 6), Ui.dp(6), Ui.dp(3), 0, Ui.dp(3), 0));
        }
    }

    private void bindTiles() {
        if (panel == null) {
            return;
        }
        for (int i = 0; i < tileViews.size() && i < tiles.list.size(); i++) {
            tileViews.get(i).bind(tiles.list.get(i));
        }
    }

    private void refreshTiles() {
        if (panel == null) {
            return;
        }
        tiles.refresh();
        bindTiles();
    }

    private void onTileClick(View v, Tiles.Tile t) {
        if (t.action) {
            Ui.haptic(v, HapticFeedbackConstants.CLOCK_TICK);
            runAction(t);
            return;
        }
        if (t.sensitive && UnlockActivity.locked(svc)) {
            Ui.haptic(v, HapticFeedbackConstants.CLOCK_TICK);
            closeNow();
            UnlockActivity.runUnlocked(svc, () -> {
                tiles.refresh();
                tiles.toggle(t);
            });
            return;
        }
        Ui.haptic(v, t.on ? HapticFeedbackConstants.TOGGLE_OFF : HapticFeedbackConstants.TOGGLE_ON);
        tiles.toggle(t);
        bindTiles();
        h.postDelayed(this::refreshTiles, 700);
        h.postDelayed(this::refreshTiles, 2000);
    }

    /** One-shot tiles: screenshot, lock, and the ones that open an app. */
    private void runAction(Tiles.Tile t) {
        switch (t.id) {
            case "screenshot":
                closeNow();
                // Wait for the panel to be gone so it isn't in the picture.
                h.postDelayed(() -> svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT), 450);
                break;
            case "lock":
                closeNow();
                svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN);
                break;
            case "camera":
                if (UnlockActivity.locked(svc)) {
                    // The secure camera opens over the lock screen without unlocking, like the lock-screen shortcut.
                    closeNow();
                    try {
                        svc.startActivity(Tiles.launchIntent("camera", true), NotifViews.balOptions());
                    } catch (Throwable e) {
                        Log.w(Shell.TAG, "camera", e);
                    }
                    break;
                }
                startUnlocked(Tiles.launchIntent("camera", false));
                break;
            default: {
                Intent i = Tiles.launchIntent(t.id, false);
                if (i != null) {
                    startUnlocked(i);
                }
            }
        }
    }

    void onMediaDismissed() {
        if (panel == null || scrollBody == null) {
            return;
        }
        AutoTransition tr = new AutoTransition();
        tr.setDuration(200);
        tr.setInterpolator(new PathInterpolator(0.2f, 0f, 0f, 1f));
        TransitionManager.beginDelayedTransition(scrollBody, tr);
        refreshMedia();
        refreshNotifications(false);
    }

    void refreshMedia() {
        if (panel == null || media == null) {
            return;
        }
        // The players are updated in place, so the carousel page and the seek bar wave survive updates.
        View card = media.update(locked);
        if (card != null) {
            if (card.getParent() != mediaHolder) {
                mediaHolder.removeAllViews();
                mediaHolder.addView(card, new FrameLayout.LayoutParams(Ui.MATCH, Ui.WRAP));
            }
            ((LinearLayout.LayoutParams) mediaHolder.getLayoutParams()).topMargin = Ui.dp(10);
        } else {
            mediaHolder.removeAllViews();
            ((LinearLayout.LayoutParams) mediaHolder.getLayoutParams()).topMargin = 0;
        }
        mediaHolder.requestLayout();
    }

    void refreshNotifications() {
        refreshNotifications(false);
    }

    void refreshNotifications(boolean force) {
        if (panel == null) {
            return;
        }
        List<NotifViews.Group> groups = notifViews.collect(NotifService.instance, locked, media.packages());
        String sig = NotifService.instance == null ? "NO_ACCESS" : NotifViews.signature(groups, locked);
        if (!force && sig.equals(lastNotifSignature)) {
            return;
        }
        lastNotifSignature = sig;
        Widgets.SwipeCard.closeOpenTray();
        int sy = scroll.getScrollY();
        notifList.removeAllViews();
        if (NotifService.instance == null) {
            TextView t = Ui.text(ctx, 14, pal.onNotifSheetVariant, 400);
            t.setText("Notification access is off for Pixel Shade.");
            t.setGravity(Gravity.CENTER);
            notifList.addView(t, Ui.lp(Ui.MATCH, Ui.WRAP, 0, Ui.dp(24), 0, 0));
            return;
        }
        if (groups.isEmpty()) {
            TextView t = Ui.text(ctx, 15, pal.onNotifSheetVariant, 400);
            t.setText("No notifications");
            t.setGravity(Gravity.CENTER);
            notifList.addView(t, Ui.lp(Ui.MATCH, Ui.WRAP, 0, Ui.dp(28), 0, Ui.dp(16)));
            LinearLayout emptyFooter = Ui.row(ctx);
            emptyFooter.setGravity(Gravity.CENTER);
            TextView history = pill("History");
            history.setOnClickListener(v -> {
                Ui.haptic(v, HapticFeedbackConstants.CLOCK_TICK);
                openHistory();
            });
            emptyFooter.addView(history);
            notifList.addView(emptyFooter, Ui.lp(Ui.MATCH, Ui.WRAP));
            return;
        }

        boolean convHeader = false;
        boolean alertHeader = false;
        boolean silentHeader = false;
        boolean anyClearable = false;
        boolean firstAlerting = true;
        List<String> clearableSilentKeys = new ArrayList<>();
        for (NotifViews.Group g : groups) {
            if (g.silent) {
                for (NotifViews.Item it : g.items) {
                    if (it.sbn.isClearable()) {
                        clearableSilentKeys.add(it.sbn.getKey());
                    }
                }
            }
        }

        for (int i = 0; i < groups.size(); i++) {
            NotifViews.Group g = groups.get(i);
            if (!g.silent && g.conversation && !convHeader) {
                convHeader = true;
                notifList.addView(sectionHeader("Conversations", null),
                        Ui.lp(Ui.MATCH, Ui.WRAP, Ui.dp(6), Ui.dp(2), Ui.dp(4), Ui.dp(8)));
            } else if (!g.silent && !g.conversation && convHeader && !alertHeader) {
                alertHeader = true;
                notifList.addView(sectionHeader("Notifications", null),
                        Ui.lp(Ui.MATCH, Ui.WRAP, Ui.dp(6), Ui.dp(12), Ui.dp(4), Ui.dp(8)));
            } else if (g.silent && !silentHeader) {
                silentHeader = true;
                Runnable clearSilent = clearableSilentKeys.isEmpty() ? null : () -> {
                    NotifService ns = NotifService.instance;
                    if (ns != null) {
                        try {
                            ns.cancelNotifications(clearableSilentKeys.toArray(new String[0]));
                        } catch (Throwable ignored) {
                        }
                    }
                };
                notifList.addView(sectionHeader("Silent", clearSilent),
                        Ui.lp(Ui.MATCH, Ui.WRAP, Ui.dp(6), i == 0 ? Ui.dp(2) : Ui.dp(14), Ui.dp(4), Ui.dp(8)));
            }
            if (firstAlerting && !locked && g.items.size() == 1 && !notifViews.expanded.contains("!" + g.key)) {
                // Like the Pixel, the newest notification starts expanded.
                notifViews.expanded.add(g.items.get(0).sbn.getKey());
                notifViews.expanded.add("!" + g.key);
            }
            firstAlerting = false;
            for (NotifViews.Item it : g.items) {
                anyClearable |= it.sbn.isClearable();
            }
            View card = notifViews.card(g, locked);
            notifList.addView(card, Ui.lp(Ui.MATCH, Ui.WRAP, 0, 0, 0, Ui.dp(5)));
        }

        LinearLayout footer = Ui.row(ctx);
        TextView history = pill("History");
        history.setOnClickListener(v -> {
            Ui.haptic(v, HapticFeedbackConstants.CLOCK_TICK);
            openHistory();
        });
        footer.addView(history, Ui.lp(Ui.WRAP, Ui.WRAP, 0, 0, Ui.dp(8), 0));

        TextView manage = pill("Manage");
        manage.setOnClickListener(v -> {
            Ui.haptic(v, HapticFeedbackConstants.CLOCK_TICK);
            startUnlocked(new Intent("android.settings.NOTIFICATION_SETTINGS").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        });
        footer.addView(manage);

        footer.addView(new View(ctx), Ui.lp(0, 1, 1));
        if (anyClearable) {
            TextView clear = pill("Clear all");
            clear.setOnClickListener(v -> {
                Ui.haptic(v, HapticFeedbackConstants.CONFIRM);
                NotifService ns = NotifService.instance;
                if (ns != null) {
                    try {
                        ns.cancelAllNotifications();
                    } catch (Throwable ignored) {
                    }
                }
                close();
            });
            footer.addView(clear);
        }
        notifList.addView(footer, Ui.lp(Ui.MATCH, Ui.WRAP, 0, Ui.dp(12), 0, 0));
        if (sy > 0) {
            scroll.post(() -> scroll.scrollTo(0, sy));
        }
    }

    private View sectionHeader(String title, Runnable onClear) {
        LinearLayout row = Ui.row(ctx);
        TextView hd = Ui.line(ctx, 13.5f, pal.onNotifSheet, 500);
        hd.setText(title);
        row.addView(hd, Ui.lp(0, Ui.WRAP, 1));
        if (onClear != null) {
            ImageView x = Ui.iconButton(ctx, R.drawable.ic_close, pal.onNotifSheet, Ui.alpha(pal.onNotifSheet, 0.10f), pal.ripple);
            x.setPadding(Ui.dp(6), Ui.dp(6), Ui.dp(6), Ui.dp(6));
            x.setContentDescription("Clear " + title.toLowerCase(Locale.ROOT) + " notifications");
            x.setOnClickListener(v -> {
                Ui.haptic(v, HapticFeedbackConstants.CONFIRM);
                onClear.run();
            });
            row.addView(x, Ui.lp(Ui.dp(28), Ui.dp(28)));
        }
        return row;
    }

    private void openHistory() {
        Intent i = new Intent("android.settings.NOTIFICATION_HISTORY").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (i.resolveActivity(svc.getPackageManager()) == null) {
            i = new Intent("android.settings.NOTIFICATION_SETTINGS").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        }
        startUnlocked(i);
    }

    private TextView pill(String s) {
        TextView t = Ui.line(ctx, 13.5f, pal.onPill, 500);
        t.setText(s);
        t.setPadding(Ui.dp(16), Ui.dp(9), Ui.dp(16), Ui.dp(9));
        t.setBackground(Ui.ripple(pal.pill, 20, pal.ripple));
        return t;
    }

    // ---- actions -----------------------------------------------------------------------------

    CharSequence appName(String pkg) {
        return notifViews != null ? notifViews.appName(pkg) : pkg;
    }

    /** Runs an action that opens something: asks to unlock first if locked, and closes the panel. */
    void closeThen(boolean lockedNow, Runnable action) {
        if (lockedNow && UnlockActivity.locked(svc)) {
            closeNow();
            UnlockActivity.runUnlocked(svc, action);
        } else {
            action.run();
            close();
        }
    }

    void unlockThen(Runnable action) {
        closeNow();
        UnlockActivity.runUnlocked(svc, action);
    }

    void startUnlocked(Intent i) {
        closeThen(locked, () -> {
            try {
                svc.startActivity(i, NotifViews.balOptions());
            } catch (Throwable t) {
                Log.w(Shell.TAG, "start failed " + i, t);
            }
        });
    }

    void sendIntent(PendingIntent pi) {
        if (notifViews != null) {
            notifViews.send(pi, null);
        }
    }

    // ---- the panel view ---------------------------------------------------------------------

    private static final int NONE = 0;
    private static final int CLOSE = 1;
    private static final int EXPAND_QS = 2;
    private static final int COLLAPSE_QS = 3;

    private final class Panel extends FrameLayout {
        private float dx0;
        private float dy0;
        private int mode;
        private boolean downInHeader;
        private boolean downAtBottomEdge;
        private float startQs;
        private VelocityTracker pvt;
        private final android.graphics.drawable.ColorDrawable scrim;

        Panel(Context c) {
            super(c);
            scrim = new android.graphics.drawable.ColorDrawable(pal.scrim);
            setBackground(scrim);
            setFocusable(true);
            setFocusableInTouchMode(true);
        }

        private android.graphics.drawable.Drawable blurDrawable;
        private java.lang.reflect.Method setBlurRadius;
        private float blurF;

        void scrimAlpha(float f) {
            scrim.setAlpha(Math.round(255 * Math.min(1f, f * 1.2f)));
        }

        /** Blur only inside the panel (not the navigation bar), using the window's own blur layer. */
        void blur(float f) {
            blurF = f;
            if (blurDrawable != null && setBlurRadius != null) {
                try {
                    setBlurRadius.invoke(blurDrawable, Math.round(f * Ui.dp(28)));
                } catch (Throwable ignored) {
                }
            }
        }

        private void setupBlur() {
            if (blurDrawable != null || !wm.isCrossWindowBlurEnabled()) {
                return;
            }
            try {
                Object vri = View.class.getMethod("getViewRootImpl").invoke(this);
                blurDrawable = (android.graphics.drawable.Drawable) vri.getClass()
                        .getMethod("createBackgroundBlurDrawable").invoke(vri);
                setBlurRadius = blurDrawable.getClass().getMethod("setBlurRadius", int.class);
                setBackground(new android.graphics.drawable.LayerDrawable(
                        new android.graphics.drawable.Drawable[]{blurDrawable, scrim}));
                blur(blurF);
            } catch (Throwable t) {
                Log.w(Shell.TAG, "blur unavailable", t);
                blurDrawable = null;
            }
        }

        private int decide(float dx, float dy) {
            if (Math.abs(dy) < slop || Math.abs(dy) < Math.abs(dx)) {
                return NONE;
            }
            if (qsFraction >= 1f) {
                return dy < 0 && !scroll.canScrollVertically(1) ? COLLAPSE_QS : NONE;
            }
            if (dy > 0 && (downInHeader || !scroll.canScrollVertically(-1))) {
                return EXPAND_QS;
            }
            if (dy < 0 && (downInHeader || downAtBottomEdge || !scroll.canScrollVertically(1))) {
                return CLOSE;
            }
            return NONE;
        }

        private void begin(MotionEvent e) {
            dx0 = e.getRawX();
            dy0 = e.getRawY();
            mode = NONE;
            int[] loc = new int[2];
            headerRow.getLocationOnScreen(loc);
            downInHeader = e.getRawY() < loc[1] + headerRow.getHeight();
            getLocationOnScreen(loc);
            downAtBottomEdge = e.getRawY() > loc[1] + getHeight() - Ui.dp(72);
            startQs = qsFraction;
            if (pvt != null) {
                pvt.recycle();
            }
            pvt = VelocityTracker.obtain();
            pvt.addMovement(e);
        }

        @Override
        public boolean onInterceptTouchEvent(MotionEvent e) {
            if (anim != null && anim.isRunning()) {
                return true;
            }
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    begin(e);
                    return false;
                case MotionEvent.ACTION_MOVE:
                    pvt.addMovement(e);
                    mode = decide(e.getRawX() - dx0, e.getRawY() - dy0);
                    if (mode != NONE) {
                        Widgets.SwipeCard.closeOpenTray();
                        dy0 = e.getRawY();
                        return true;
                    }
                    return false;
                default:
                    return false;
            }
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    begin(e);
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    if (pvt != null) {
                        pvt.addMovement(e);
                    }
                    float dy = e.getRawY() - dy0;
                    if (mode == NONE) {
                        mode = decide(e.getRawX() - dx0, dy);
                        if (mode != NONE) {
                            dy0 = e.getRawY();
                            dy = 0;
                        }
                    }
                    if (mode == CLOSE) {
                        if (anim != null) {
                            anim.cancel();
                        }
                        setExpansion(Math.max(0f, Math.min(1f, 1f + dy / openDistance())));
                    } else if (mode == EXPAND_QS || mode == COLLAPSE_QS) {
                        if (qsAnim != null) {
                            qsAnim.cancel();
                        }
                        setQsFraction(startQs + dy / Ui.dp(220));
                    }
                    return true;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL: {
                    float v = 0;
                    if (pvt != null) {
                        pvt.computeCurrentVelocity(1000);
                        v = pvt.getYVelocity();
                    }
                    if (mode == NONE) {
                        float moved = Math.abs(e.getRawY() - dy0) + Math.abs(e.getRawX() - dx0);
                        if (e.getActionMasked() == MotionEvent.ACTION_UP && moved < slop) {
                            if (qsFraction >= 1f) {
                                animateQs(0f);
                            } else {
                                close();
                            }
                        }
                    } else if (mode == CLOSE) {
                        if (v < -600 || expansion < 0.7f) {
                            animateTo(0f, Shade.this::removePanel);
                        } else {
                            animateTo(1f, null);
                        }
                    } else if (mode == EXPAND_QS) {
                        animateQs(v > 500 || qsFraction > 0.3f ? 1f : 0f);
                    } else if (mode == COLLAPSE_QS) {
                        animateQs(v < -500 || qsFraction < 0.7f ? 0f : 1f);
                    }
                    mode = NONE;
                    return true;
                }
                default:
                    return true;
            }
        }

        @Override
        public boolean dispatchKeyEvent(KeyEvent e) {
            if (e.getKeyCode() == KeyEvent.KEYCODE_BACK) {
                if (e.getAction() == KeyEvent.ACTION_UP) {
                    if (qsFraction > 0f) {
                        animateQs(0f);
                    } else {
                        close();
                    }
                }
                return true;
            }
            return super.dispatchKeyEvent(e);
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            setupBlur();
            requestFocus();
        }
    }
}
