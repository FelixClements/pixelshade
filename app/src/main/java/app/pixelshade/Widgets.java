package app.pixelshade;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

final class Widgets {
    private Widgets() {
    }

    /** One large Quick Settings tile: icon, label, state. */
    static final class TileView extends LinearLayout {
        final ImageView icon;
        final TextView label;
        final TextView secondary;
        final ImageView chevron;
        private final Pal p;
        private boolean bound;
        private boolean boundOn;
        private int boundIcon;
        private String boundLabel;
        private String boundSecondary;
        private boolean boundDetail;

        TileView(Context c, Pal p) {
            super(c);
            this.p = p;
            setOrientation(HORIZONTAL);
            setGravity(Gravity.CENTER_VERTICAL);
            setPadding(Ui.dp(18), 0, Ui.dp(12), 0);
            setClickable(true);
            setLongClickable(true);
            icon = new ImageView(c);
            addView(icon, Ui.lp(Ui.dp(22), Ui.dp(22)));
            LinearLayout col = Ui.column(c);
            label = Ui.line(c, 14, 0, 500);
            secondary = Ui.line(c, 13, 0, 400);
            col.addView(label);
            LinearLayout.LayoutParams sp = Ui.lp(Ui.WRAP, Ui.WRAP);
            sp.topMargin = Ui.dp(3);
            col.addView(secondary, sp);
            LinearLayout.LayoutParams cp = Ui.lp(0, Ui.WRAP, 1);
            cp.leftMargin = Ui.dp(14);
            addView(col, cp);
            chevron = new ImageView(c);
            chevron.setImageResource(R.drawable.ic_chevron);
            chevron.setPadding(Ui.dp(4), Ui.dp(6), 0, Ui.dp(6));
            addView(chevron, Ui.lp(Ui.dp(24), Ui.dp(32)));
        }

        void bind(Tiles.Tile t) {
            boolean stateChanged = !bound || boundOn != t.on;
            boolean iconChanged = !bound || boundIcon != t.icon;
            boolean labelChanged = !bound || !java.util.Objects.equals(boundLabel, t.label);
            boolean secChanged = !bound || !java.util.Objects.equals(boundSecondary, t.secondary);
            boolean detailChanged = !bound || boundDetail != t.detail;
            if (!stateChanged && !iconChanged && !labelChanged && !secChanged && !detailChanged) {
                return;
            }
            bound = true;
            boundOn = t.on;
            boundIcon = t.icon;
            boundLabel = t.label;
            boundSecondary = t.secondary;
            boundDetail = t.detail;

            int bg = t.on ? p.tileOn : p.tileOff;
            int fg = t.on ? p.tileOnFg : p.tileOffFg;
            int fg2 = t.on ? p.tileOnFg2 : p.tileOffFg2;
            if (stateChanged) {
                setBackground(Ui.ripple(bg, 20, Ui.alpha(fg, 0.18f)));
                icon.setImageTintList(ColorStateList.valueOf(fg));
                label.setTextColor(fg);
                secondary.setTextColor(fg2);
                chevron.setImageTintList(ColorStateList.valueOf(fg));
            }
            if (iconChanged) {
                icon.setImageResource(t.icon);
            }
            if (labelChanged) {
                label.setText(t.label);
            }
            if (secChanged) {
                secondary.setText(t.secondary);
                secondary.setVisibility(t.secondary == null ? GONE : VISIBLE);
            }
            if (detailChanged) {
                chevron.setVisibility(t.detail ? VISIBLE : GONE);
            }
            if (labelChanged || secChanged) {
                setContentDescription(t.secondary == null ? t.label : t.label + ", " + t.secondary);
            }
        }
    }

    /**
     * Tiles in pages of 2 columns x 4 rows. When collapsed only the first two rows are shown,
     * which are exactly the first four tiles, like the Pixel's small Quick Settings.
     */
    static final class TilePager extends ViewGroup {
        static final int COLS = 2;
        static final int ROWS = 4;
        static final int PER_PAGE = COLS * ROWS;
        private final int tileH = Ui.dp(72);
        private final int gap = Ui.dp(8);
        private float rows = 2f;
        private int page;
        boolean pagingEnabled;
        private float downX;
        private float downY;
        private int startScroll;
        private boolean dragging;
        private VelocityTracker vt;
        private ValueAnimator pageAnim;
        private final int slop;
        Runnable onPageChanged;

        TilePager(Context c) {
            super(c);
            setClipChildren(true);
            setClipToPadding(true);
            slop = ViewConfiguration.get(c).getScaledTouchSlop();
        }

        int pages() {
            return Math.max(1, (getChildCount() + PER_PAGE - 1) / PER_PAGE);
        }

        int page() {
            return page;
        }

        private int stride() {
            return getWidth() + gap;
        }

        void setRows(float r) {
            rows = r;
            for (int i = 0; i < getChildCount(); i++) {
                int row = (i % PER_PAGE) / COLS;
                View v = getChildAt(i);
                if (row < 2) {
                    v.setAlpha(1f);
                } else {
                    float a = Math.max(0f, Math.min(1f, (r - row) + 0.6f));
                    v.setAlpha(i / PER_PAGE == 0 ? a : 1f);
                }
            }
            requestLayout();
        }

        @Override
        protected void onMeasure(int wSpec, int hSpec) {
            int w = MeasureSpec.getSize(wSpec);
            int colW = (w - gap * (COLS - 1)) / COLS;
            for (int i = 0; i < getChildCount(); i++) {
                getChildAt(i).measure(MeasureSpec.makeMeasureSpec(colW, MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(tileH, MeasureSpec.EXACTLY));
            }
            int h = Math.round(rows * (tileH + gap) - gap);
            setMeasuredDimension(w, h);
        }

        @Override
        protected void onLayout(boolean changed, int l, int t, int r, int b) {
            int w = r - l;
            int s = w + gap;
            int colW = (w - gap * (COLS - 1)) / COLS;
            for (int i = 0; i < getChildCount(); i++) {
                int pg = i / PER_PAGE;
                int idx = i % PER_PAGE;
                int row = idx / COLS;
                int col = idx % COLS;
                int x = pg * s + col * (colW + gap);
                int y = row * (tileH + gap);
                getChildAt(i).layout(x, y, x + colW, y + tileH);
            }
            if (!dragging && (pageAnim == null || !pageAnim.isRunning())) {
                scrollTo(page * s, 0);
            }
        }

        @Override
        public boolean onInterceptTouchEvent(MotionEvent e) {
            if (!pagingEnabled || pages() < 2) {
                return false;
            }
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = e.getRawX();
                    downY = e.getRawY();
                    dragging = pageAnim != null && pageAnim.isRunning();
                    if (pageAnim != null) {
                        pageAnim.cancel();
                    }
                    startScroll = getScrollX();
                    startTracking(e);
                    if (dragging) {
                        getParent().requestDisallowInterceptTouchEvent(true);
                        return true;
                    }
                    break;
                case MotionEvent.ACTION_MOVE:
                    track(e);
                    float dx = e.getRawX() - downX;
                    float dy = e.getRawY() - downY;
                    if (Math.abs(dx) > slop && Math.abs(dx) > Math.abs(dy)) {
                        dragging = true;
                        startScroll = getScrollX();
                        downX = e.getRawX();
                        getParent().requestDisallowInterceptTouchEvent(true);
                        return true;
                    }
                    break;
                default:
                    break;
            }
            return false;
        }

        private void startTracking(MotionEvent e) {
            if (vt != null) {
                vt.recycle();
            }
            vt = VelocityTracker.obtain();
            track(e);
        }

        private void track(MotionEvent e) {
            if (vt != null) {
                MotionEvent copy = MotionEvent.obtain(e);
                copy.setLocation(e.getRawX(), e.getRawY());
                vt.addMovement(copy);
                copy.recycle();
            }
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            if (!dragging) {
                // A swipe that starts on empty space (e.g. the half-empty last page) lands here, not in
                // onInterceptTouchEvent, so the drag has to be detected here too.
                if (!pagingEnabled || pages() < 2) {
                    return false;
                }
                if (e.getActionMasked() == MotionEvent.ACTION_DOWN) {
                    downX = e.getRawX();
                    downY = e.getRawY();
                    if (pageAnim != null) {
                        pageAnim.cancel();
                    }
                    startScroll = getScrollX();
                    startTracking(e);
                    return true;
                }
                if (e.getActionMasked() != MotionEvent.ACTION_MOVE) {
                    return true;
                }
                track(e);
                float dx = e.getRawX() - downX;
                float dy = e.getRawY() - downY;
                if (Math.abs(dx) <= slop || Math.abs(dx) <= Math.abs(dy)) {
                    return true;
                }
                dragging = true;
                startScroll = getScrollX();
                downX = e.getRawX();
                getParent().requestDisallowInterceptTouchEvent(true);
            }
            track(e);
            int w = getWidth();
            int s = stride();
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_MOVE: {
                    int x = Math.round(startScroll - (e.getRawX() - downX));
                    x = Math.max(-w / 6, Math.min((pages() - 1) * s + w / 6, x));
                    scrollTo(x, 0);
                    break;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL: {
                    float v = 0;
                    if (vt != null) {
                        vt.computeCurrentVelocity(1000);
                        v = vt.getXVelocity();
                        vt.recycle();
                        vt = null;
                    }
                    float pos = getScrollX() / (float) Math.max(1, s);
                    int target;
                    if (Math.abs(v) > 800) {
                        target = v < 0 ? (int) Math.floor(pos) + 1 : (int) Math.ceil(pos) - 1;
                    } else {
                        target = Math.round(pos);
                    }
                    dragging = false;
                    setPage(Math.max(0, Math.min(pages() - 1, target)), true);
                    break;
                }
                default:
                    break;
            }
            return true;
        }

        void setPage(int p, boolean animate) {
            int clamped = Math.max(0, Math.min(pages() - 1, p));
            boolean changed = clamped != page;
            page = clamped;
            if (pageAnim != null) {
                pageAnim.cancel();
                pageAnim = null;
            }
            int target = clamped * stride();
            if (animate && getWidth() > 0 && getScrollX() != target) {
                ValueAnimator a = ValueAnimator.ofInt(getScrollX(), target);
                a.setDuration(260);
                a.setInterpolator(new PathInterpolator(0.2f, 0f, 0f, 1f));
                a.addUpdateListener(an -> scrollTo((int) an.getAnimatedValue(), 0));
                a.addListener(new AnimatorListenerAdapter() {
                    @Override
                    public void onAnimationEnd(Animator animation) {
                        if (pageAnim == animation) {
                            pageAnim = null;
                        }
                    }

                    @Override
                    public void onAnimationCancel(Animator animation) {
                        if (pageAnim == animation) {
                            pageAnim = null;
                        }
                    }
                });
                pageAnim = a;
                a.start();
            } else if (getWidth() > 0) {
                scrollTo(target, 0);
            }
            if (changed && onPageChanged != null) {
                onPageChanged.run();
            }
        }
    }

    /** Thick Material 3 brightness slider with the sun icon riding at the end of the fill. */
    static final class Slider extends View {
        interface Listener {
            void onChange(float pos, boolean done);
        }

        private final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Drawable sun;
        private final RectF r = new RectF();
        private float pos;
        private int edgeState;
        Listener listener;
        /** True while a finger is on the slider, so live updates don't fight the drag. */
        boolean dragging;

        Slider(Context c, Pal p) {
            super(c);
            track.setColor(p.sliderTrack);
            fill.setColor(p.sliderFill);
            sun = c.getDrawable(R.drawable.ic_sun).mutate();
            sun.setTint(p.sliderIcon);
            setContentDescription("Brightness");
        }

        void setPos(float p) {
            pos = Math.max(0f, Math.min(1f, p));
            invalidate();
        }

        private void checkEdge() {
            int next = pos <= 0.001f ? -1 : pos >= 0.999f ? 1 : 0;
            if (next != 0 && next != edgeState) {
                Ui.haptic(this, HapticFeedbackConstants.GESTURE_THRESHOLD_ACTIVATE);
            }
            edgeState = next;
        }

        @Override
        protected void onMeasure(int w, int h) {
            setMeasuredDimension(MeasureSpec.getSize(w), Ui.dp(48));
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth();
            float h = getHeight();
            float rad = h / 2f;
            r.set(0, 0, w, h);
            canvas.drawRoundRect(r, rad, rad, track);
            float fw = h + pos * (w - h);
            r.set(0, 0, fw, h);
            canvas.drawRoundRect(r, rad, rad, fill);
            int s = Ui.dp(20);
            int cx = Math.round(fw - rad);
            int cy = Math.round(rad);
            sun.setBounds(cx - s / 2, cy - s / 2, cx + s / 2, cy + s / 2);
            sun.draw(canvas);
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            float h = getHeight();
            float p = (e.getX() - h / 2f) / (getWidth() - h);
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    getParent().requestDisallowInterceptTouchEvent(true);
                    dragging = true;
                    edgeState = 0;
                    setPos(p);
                    checkEdge();
                    if (listener != null) {
                        listener.onChange(pos, false);
                    }
                    return true;
                case MotionEvent.ACTION_MOVE:
                    setPos(p);
                    checkEdge();
                    if (listener != null) {
                        listener.onChange(pos, false);
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    dragging = false;
                    edgeState = 0;
                    if (listener != null) {
                        listener.onChange(pos, true);
                    }
                    return true;
                default:
                    return true;
            }
        }
    }

    /**
     * Wraps a notification card with Pixel-style swipe physics: partial swipe reveals Snooze &
     * Settings buttons behind the card, full swipe fires a haptic tick and animates height collapse.
     */
    static final class SwipeCard extends FrameLayout {
        private static SwipeCard openTray;

        Runnable onDismiss;
        Runnable onSettings;
        Runnable onSnooze;
        boolean dismissable;
        boolean swipeEnabled = true;

        private final Pal pal;
        private View content;
        private LinearLayout tray;
        private float downX;
        private float downY;
        private float startTx;
        private boolean dragging;
        private boolean crossedThreshold;
        private int snappedSide; // -1 = shifted left, 0 = closed, +1 = shifted right
        private VelocityTracker vt;
        private final int slop;

        SwipeCard(Context c, Pal pal) {
            super(c);
            this.pal = pal;
            setClipChildren(false);
            setClipToPadding(false);
            slop = ViewConfiguration.get(c).getScaledTouchSlop();
        }

        static void closeOpenTray() {
            if (openTray != null) {
                openTray.snapClosed();
                openTray = null;
            }
        }

        void setContent(View v) {
            removeAllViews();
            content = v;
            tray = buildTray();
            if (tray != null) {
                addView(tray, new LayoutParams(Ui.WRAP, Ui.MATCH, Gravity.START | Gravity.CENTER_VERTICAL));
            }
            addView(content, new LayoutParams(Ui.MATCH, Ui.WRAP));
        }

        void setSwipeEnabled(boolean enabled) {
            swipeEnabled = enabled;
            if (!enabled) {
                snapClosed();
            }
        }

        private LinearLayout buildTray() {
            if (onSettings == null && onSnooze == null) {
                return null;
            }
            LinearLayout row = Ui.row(getContext());
            row.setPadding(Ui.dp(8), 0, Ui.dp(8), 0);
            row.setVisibility(GONE);
            row.setAlpha(0f);
            if (onSettings != null) {
                ImageView gear = Ui.iconButton(getContext(), R.drawable.ic_settings, pal.onNotifSheet, pal.pill, pal.ripple);
                gear.setContentDescription("Notification settings");
                gear.setOnClickListener(v -> {
                    Ui.haptic(v, HapticFeedbackConstants.CLOCK_TICK);
                    snapClosed();
                    onSettings.run();
                });
                row.addView(gear, Ui.lp(Ui.dp(42), Ui.dp(42), Ui.dp(4), 0, Ui.dp(4), 0));
            }
            if (onSnooze != null) {
                ImageView snooze = Ui.iconButton(getContext(), R.drawable.ic_snooze, pal.onNotifSheet, pal.pill, pal.ripple);
                snooze.setContentDescription("Snooze notification");
                snooze.setOnClickListener(v -> {
                    Ui.haptic(v, HapticFeedbackConstants.CONFIRM);
                    animateCollapse(onSnooze);
                });
                row.addView(snooze, Ui.lp(Ui.dp(42), Ui.dp(42), Ui.dp(4), 0, Ui.dp(4), 0));
            }
            return row;
        }

        private float trayWidth() {
            int count = (onSettings != null ? 1 : 0) + (onSnooze != null ? 1 : 0);
            return count == 0 ? 0f : Ui.dp(count * 50 + 16);
        }

        private void positionTray(float tx) {
            if (tray == null) {
                return;
            }
            if (Math.abs(tx) < Ui.dp(4)) {
                tray.setVisibility(GONE);
                tray.setAlpha(0f);
                return;
            }
            LayoutParams lp = (LayoutParams) tray.getLayoutParams();
            int wantGravity = (tx > 0 ? Gravity.START : Gravity.END) | Gravity.CENTER_VERTICAL;
            if (lp.gravity != wantGravity) {
                lp.gravity = wantGravity;
                tray.setLayoutParams(lp);
            }
            tray.setVisibility(VISIBLE);
            float tw = Math.max(1f, trayWidth());
            tray.setAlpha(Math.min(1f, Math.abs(tx) / (tw * 0.7f)));
        }

        void snapClosed() {
            if (content == null) {
                return;
            }
            snappedSide = 0;
            if (openTray == this) {
                openTray = null;
            }
            content.animate().translationX(0f).alpha(1f).setDuration(200)
                    .setInterpolator(new PathInterpolator(0.2f, 0f, 0f, 1f))
                    .setUpdateListener(a -> positionTray(content.getTranslationX()))
                    .withEndAction(() -> positionTray(0f)).start();
        }

        void animateCollapse(Runnable end) {
            if (openTray == this) {
                openTray = null;
            }
            if (tray != null) {
                tray.setVisibility(GONE);
            }
            int startH = getHeight();
            if (startH <= 0) {
                setVisibility(GONE);
                if (end != null) {
                    end.run();
                }
                return;
            }
            ViewGroup.LayoutParams lp = getLayoutParams();
            ValueAnimator a = ValueAnimator.ofInt(startH, 0);
            a.setDuration(170);
            a.setInterpolator(new PathInterpolator(0.2f, 0f, 0f, 1f));
            a.addUpdateListener(an -> {
                lp.height = (int) an.getAnimatedValue();
                setLayoutParams(lp);
                setAlpha(1f - an.getAnimatedFraction());
            });
            a.addListener(new AnimatorListenerAdapter() {
                @Override
                public void onAnimationEnd(Animator animation) {
                    setVisibility(GONE);
                    if (end != null) {
                        end.run();
                    }
                }
            });
            a.start();
        }

        @Override
        public boolean onInterceptTouchEvent(MotionEvent e) {
            if (!swipeEnabled || content == null || (!dismissable && tray == null)) {
                return false;
            }
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    if (openTray != null && openTray != this) {
                        openTray.snapClosed();
                    }
                    downX = e.getRawX();
                    downY = e.getRawY();
                    startTx = content.getTranslationX();
                    dragging = false;
                    crossedThreshold = false;
                    if (vt != null) {
                        vt.recycle();
                    }
                    vt = VelocityTracker.obtain();
                    vt.addMovement(e);
                    break;
                case MotionEvent.ACTION_MOVE: {
                    if (vt != null) {
                        vt.addMovement(e);
                    }
                    float dx = e.getRawX() - downX;
                    float dy = e.getRawY() - downY;
                    if (Math.abs(dx) > slop && Math.abs(dx) > Math.abs(dy) * 1.4f) {
                        dragging = true;
                        content.animate().cancel();
                        getParent().requestDisallowInterceptTouchEvent(true);
                        return true;
                    }
                    break;
                }
                case MotionEvent.ACTION_UP:
                    if (snappedSide != 0 && !dragging) {
                        // Tapping the shifted card closes the tray instead of opening the notification.
                        float lx = e.getX();
                        float tx = content.getTranslationX();
                        boolean tappedCard = (tx > 0 && lx > tx) || (tx < 0 && lx < getWidth() + tx);
                        if (tappedCard) {
                            snapClosed();
                            return true;
                        }
                    }
                    break;
                default:
                    break;
            }
            return false;
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            if (!dragging || content == null) {
                return false;
            }
            if (vt != null) {
                vt.addMovement(e);
            }
            float rawTx = startTx + (e.getRawX() - downX);
            float w = Math.max(1f, getWidth());
            float tw = trayWidth();
            float tx = rawTx;
            if (!dismissable && tw > 0) {
                // Non-dismissable cards can peek open to reveal Settings, with rubber-band beyond.
                float abs = Math.abs(rawTx);
                if (abs > tw) {
                    tx = Math.signum(rawTx) * (tw + (abs - tw) * 0.2f);
                }
            }
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_MOVE:
                    content.setTranslationX(tx);
                    if (dismissable) {
                        float frac = Math.max(0f, (Math.abs(tx) - tw) / Math.max(1f, w - tw));
                        content.setAlpha(1f - Math.min(1f, frac) * 0.65f);
                        boolean past = Math.abs(tx) > w * 0.42f;
                        if (past != crossedThreshold) {
                            crossedThreshold = past;
                            Ui.haptic(this, past ? HapticFeedbackConstants.GESTURE_THRESHOLD_ACTIVATE
                                    : HapticFeedbackConstants.GESTURE_THRESHOLD_DEACTIVATE);
                        }
                    }
                    positionTray(tx);
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL: {
                    float v = 0;
                    if (vt != null) {
                        vt.computeCurrentVelocity(1000);
                        v = vt.getXVelocity();
                        vt.recycle();
                        vt = null;
                    }
                    boolean out = dismissable && (Math.abs(tx) > w * 0.42f
                            || (Math.abs(v) > Ui.dp(550) && Math.signum(v) == Math.signum(tx) && Math.abs(tx) > Ui.dp(28)));
                    if (out) {
                        if (!crossedThreshold) {
                            Ui.haptic(this, HapticFeedbackConstants.GESTURE_THRESHOLD_ACTIVATE);
                        }
                        float dir = Math.signum(tx == 0 ? v : tx);
                        if (tray != null) {
                            tray.setVisibility(INVISIBLE);
                        }
                        content.animate().translationX(dir * w).alpha(0f).setDuration(160)
                                .setInterpolator(new PathInterpolator(0.2f, 0f, 0f, 1f))
                                .withEndAction(() -> animateCollapse(onDismiss)).start();
                    } else if (tw > 0 && Math.abs(tx) > tw * 0.55f
                            && !(snappedSide != 0 && Math.signum(e.getRawX() - downX) == -snappedSide)) {
                        // Snap open to partial-swipe detent revealing Settings & Snooze
                        int side = tx >= 0 ? 1 : -1;
                        snappedSide = side;
                        openTray = this;
                        Ui.haptic(this, HapticFeedbackConstants.CLOCK_TICK);
                        content.animate().translationX(side * tw).alpha(1f).setDuration(200)
                                .setInterpolator(new PathInterpolator(0.2f, 0f, 0f, 1f))
                                .setUpdateListener(a -> positionTray(content.getTranslationX())).start();
                    } else {
                        snapClosed();
                    }
                    dragging = false;
                    return true;
                }
                default:
                    return true;
            }
        }
    }
}
