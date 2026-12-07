package app.pixelshade;

import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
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
            int bg = t.on ? p.tileOn : p.tileOff;
            int fg = t.on ? p.tileOnFg : p.tileOffFg;
            int fg2 = t.on ? p.tileOnFg2 : p.tileOffFg2;
            setBackground(Ui.ripple(bg, 20, Ui.alpha(fg, 0.18f)));
            icon.setImageResource(t.icon);
            icon.setImageTintList(ColorStateList.valueOf(fg));
            label.setText(t.label);
            label.setTextColor(fg);
            secondary.setText(t.secondary);
            secondary.setTextColor(fg2);
            secondary.setVisibility(t.secondary == null ? GONE : VISIBLE);
            chevron.setVisibility(t.detail ? VISIBLE : GONE);
            chevron.setImageTintList(ColorStateList.valueOf(fg));
            setContentDescription(t.secondary == null ? t.label : t.label + ", " + t.secondary);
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
            int colW = (w - gap * (COLS - 1)) / COLS;
            for (int i = 0; i < getChildCount(); i++) {
                int pg = i / PER_PAGE;
                int idx = i % PER_PAGE;
                int row = idx / COLS;
                int col = idx % COLS;
                int x = pg * w + col * (colW + gap);
                int y = row * (tileH + gap);
                getChildAt(i).layout(x, y, x + colW, y + tileH);
            }
            scrollTo(page * w, 0);
        }

        @Override
        public boolean onInterceptTouchEvent(MotionEvent e) {
            if (!pagingEnabled || pages() < 2) {
                return false;
            }
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = e.getX();
                    downY = e.getY();
                    dragging = false;
                    startTracking(e);
                    break;
                case MotionEvent.ACTION_MOVE:
                    track(e);
                    float dx = e.getX() - downX;
                    float dy = e.getY() - downY;
                    if (Math.abs(dx) > slop && Math.abs(dx) > Math.abs(dy)) {
                        dragging = true;
                        startScroll = getScrollX();
                        downX = e.getX();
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
            vt.addMovement(e);
        }

        private void track(MotionEvent e) {
            if (vt != null) {
                vt.addMovement(e);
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
                    downX = e.getX();
                    downY = e.getY();
                    startTracking(e);
                    return true;
                }
                if (e.getActionMasked() != MotionEvent.ACTION_MOVE) {
                    return true;
                }
                track(e);
                float dx = e.getX() - downX;
                float dy = e.getY() - downY;
                if (Math.abs(dx) <= slop || Math.abs(dx) <= Math.abs(dy)) {
                    return true;
                }
                dragging = true;
                startScroll = getScrollX();
                downX = e.getX();
                getParent().requestDisallowInterceptTouchEvent(true);
            }
            track(e);
            int w = getWidth();
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_MOVE: {
                    int x = Math.round(startScroll - (e.getX() - downX));
                    x = Math.max(-w / 6, Math.min((pages() - 1) * w + w / 6, x));
                    scrollTo(x, 0);
                    break;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL: {
                    float v = 0;
                    if (vt != null) {
                        vt.computeCurrentVelocity(1000);
                        v = vt.getXVelocity();
                    }
                    int target = Math.round(getScrollX() / (float) w);
                    if (Math.abs(v) > 800) {
                        target = v < 0 ? page + 1 : page - 1;
                    }
                    setPage(Math.max(0, Math.min(pages() - 1, target)), true);
                    dragging = false;
                    break;
                }
                default:
                    break;
            }
            return true;
        }

        void setPage(int p, boolean animate) {
            page = p;
            int target = p * getWidth();
            if (animate) {
                ValueAnimator a = ValueAnimator.ofInt(getScrollX(), target);
                a.setDuration(260);
                a.setInterpolator(new DecelerateInterpolator(1.6f));
                a.addUpdateListener(an -> scrollTo((int) an.getAnimatedValue(), 0));
                a.start();
            } else {
                scrollTo(target, 0);
            }
            if (onPageChanged != null) {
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
                    setPos(p);
                    if (listener != null) {
                        listener.onChange(pos, false);
                    }
                    return true;
                case MotionEvent.ACTION_MOVE:
                    setPos(p);
                    if (listener != null) {
                        listener.onChange(pos, false);
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    dragging = false;
                    if (listener != null) {
                        listener.onChange(pos, true);
                    }
                    return true;
                default:
                    return true;
            }
        }
    }

    /** Wraps a notification card so it can be swiped sideways to dismiss it. */
    static final class SwipeCard extends FrameLayout {
        Runnable onDismiss;
        boolean dismissable;
        private float downX;
        private float downY;
        private boolean dragging;
        private VelocityTracker vt;
        private final int slop;

        SwipeCard(Context c) {
            super(c);
            slop = ViewConfiguration.get(c).getScaledTouchSlop();
        }

        @Override
        public boolean onInterceptTouchEvent(MotionEvent e) {
            if (!dismissable) {
                return false;
            }
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = e.getRawX();
                    downY = e.getRawY();
                    dragging = false;
                    if (vt != null) {
                        vt.recycle();
                    }
                    vt = VelocityTracker.obtain();
                    vt.addMovement(e);
                    break;
                case MotionEvent.ACTION_MOVE: {
                    vt.addMovement(e);
                    float dx = e.getRawX() - downX;
                    float dy = e.getRawY() - downY;
                    if (Math.abs(dx) > slop && Math.abs(dx) > Math.abs(dy) * 1.5f) {
                        dragging = true;
                        getParent().requestDisallowInterceptTouchEvent(true);
                        return true;
                    }
                    break;
                }
                default:
                    break;
            }
            return false;
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            if (!dragging) {
                return false;
            }
            if (vt != null) {
                vt.addMovement(e);
            }
            float dx = e.getRawX() - downX;
            float w = getWidth();
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_MOVE:
                    setTranslationX(dx);
                    setAlpha(1f - Math.min(1f, Math.abs(dx) / w) * 0.7f);
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL: {
                    float v = 0;
                    if (vt != null) {
                        vt.computeCurrentVelocity(1000);
                        v = vt.getXVelocity();
                    }
                    boolean out = Math.abs(dx) > w * 0.4f || (Math.abs(v) > 1200 && Math.signum(v) == Math.signum(dx));
                    if (out) {
                        float dir = Math.signum(dx == 0 ? v : dx);
                        animate().translationX(dir * w).alpha(0f).setDuration(180).withEndAction(() -> {
                            if (onDismiss != null) {
                                onDismiss.run();
                            }
                        }).start();
                    } else {
                        animate().translationX(0).alpha(1f).setDuration(200).start();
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
