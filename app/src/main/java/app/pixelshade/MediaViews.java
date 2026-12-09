package app.pixelshade;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.media.session.MediaController;
import android.media.session.PlaybackState;
import android.os.SystemClock;
import android.util.TypedValue;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.animation.PathInterpolator;

/** Views used by the media player: the art background, the squiggly seek bar and the carousel. */
final class MediaViews {
    private MediaViews() {
    }

    /**
     * Album art cropped to the card with the colour scrim on top. Unlike an ImageView it has no
     * intrinsic size, so the art never changes the height of the card.
     */
    static final class ArtDrawable extends Drawable {
        private final Paint bmpPaint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
        private final Paint scrim = new Paint();
        private final Matrix m = new Matrix();
        private Bitmap art;
        private MediaColors colors;

        void set(Bitmap art, MediaColors colors) {
            this.art = art;
            this.colors = colors;
            updateShader(getBounds());
            invalidateSelf();
        }

        @Override
        protected void onBoundsChange(Rect b) {
            updateShader(b);
        }

        private void updateShader(Rect b) {
            if (colors == null || b.isEmpty()) {
                return;
            }
            // Text sits on the left, so the scrim is denser there and lets more art through on the right.
            float a0 = art != null ? 0.86f : 1f;
            float a1 = art != null ? 0.62f : 1f;
            scrim.setShader(new LinearGradient(b.left, 0, b.right, 0,
                    new int[]{Ui.alpha(colors.bgStart, a0), Ui.alpha(colors.bgEnd, (a0 + a1) / 2), Ui.alpha(colors.bgEnd, a1)},
                    new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
        }

        @Override
        public void draw(Canvas c) {
            Rect b = getBounds();
            if (art != null && !art.isRecycled()) {
                float s = Math.max(b.width() / (float) art.getWidth(), b.height() / (float) art.getHeight());
                m.setScale(s, s);
                m.postTranslate(b.left + (b.width() - art.getWidth() * s) / 2f, b.top + (b.height() - art.getHeight() * s) / 2f);
                c.save();
                c.clipRect(b);
                c.drawBitmap(art, m, bmpPaint);
                c.restore();
            }
            c.drawRect(b, scrim);
        }

        @Override
        public void setAlpha(int alpha) {
        }

        @Override
        public void setColorFilter(ColorFilter cf) {
        }

        @Override
        public int getOpacity() {
            return PixelFormat.OPAQUE;
        }
    }

    /**
     * The Pixel media seek bar: a wave up to the playing position that moves while playing and flattens
     * when paused, a flat dim line after it, and the elapsed and total times underneath. Drag to seek.
     */
    static final class Seek extends View {
        static final float CENTER_DP = 20;
        private final Paint wave = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint thumb = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint time = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final float waveLen = Ui.dp(20);
        private final float ampMax = Ui.dp(2.5f);
        private final float speed = Ui.dp(10);
        private MediaController mc;
        private PlaybackState state;
        private long duration;
        private boolean canSeek;
        private float amp;
        private float phase;
        private long lastFrame;
        private boolean scrubbing;
        private float scrubFrac;
        private long seekTarget = -1;
        private long seekAt;

        Seek(Context c) {
            super(c);
            wave.setStyle(Paint.Style.STROKE);
            wave.setStrokeWidth(Ui.dp(2.5f));
            wave.setStrokeCap(Paint.Cap.ROUND);
            wave.setStrokeJoin(Paint.Join.ROUND);
            track.setStyle(Paint.Style.STROKE);
            track.setStrokeWidth(Ui.dp(2.5f));
            track.setStrokeCap(Paint.Cap.ROUND);
            time.setTextSize(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 12, c.getResources().getDisplayMetrics()));
            time.setTypeface(Ui.font(500));
            time.setFontFeatureSettings("tnum");
        }

        void bind(MediaController mc, PlaybackState st, long duration, MediaColors col) {
            boolean first = this.mc == null || !this.mc.getSessionToken().equals(mc.getSessionToken());
            this.mc = mc;
            this.state = st;
            this.duration = duration;
            canSeek = duration > 0 && st != null && (st.getActions() & PlaybackState.ACTION_SEEK_TO) != 0;
            if (first) {
                amp = playing() ? 1f : 0f;
            }
            if (seekTarget >= 0 && st != null && st.getLastPositionUpdateTime() >= seekAt) {
                seekTarget = -1;
            }
            wave.setColor(col.text);
            thumb.setColor(col.text);
            track.setColor(Ui.alpha(col.text, 0.3f));
            time.setColor(col.text2);
            setVisibility(duration > 0 ? VISIBLE : INVISIBLE);
            invalidate();
        }

        private boolean playing() {
            return state != null && state.getState() == PlaybackState.STATE_PLAYING;
        }

        private long position() {
            long now = SystemClock.elapsedRealtime();
            if (seekTarget >= 0) {
                return seekTarget + (playing() ? now - seekAt : 0);
            }
            if (state == null) {
                return 0;
            }
            long pos = state.getPosition();
            if (playing() && state.getLastPositionUpdateTime() > 0) {
                pos += (long) ((now - state.getLastPositionUpdateTime()) * state.getPlaybackSpeed());
            }
            return pos;
        }

        private float left() {
            return Ui.dp(4);
        }

        private float right() {
            return getWidth() - Ui.dp(4);
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            lastFrame = 0;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas c) {
            if (duration <= 0) {
                return;
            }
            long now = SystemClock.uptimeMillis();
            float dt = lastFrame == 0 ? 0f : Math.min(0.1f, (now - lastFrame) / 1000f);
            lastFrame = now;
            boolean moving = playing() && !scrubbing;
            float target = moving ? 1f : 0f;
            if (amp != target) {
                amp = target > amp ? Math.min(target, amp + dt / 0.35f) : Math.max(target, amp - dt / 0.35f);
            }
            if (moving) {
                phase = (phase + dt * speed) % waveLen;
            }

            float l = left();
            float r = right();
            float cy = Ui.dp(CENTER_DP);
            float frac = scrubbing ? scrubFrac : Math.max(0f, Math.min(1f, position() / (float) duration));
            float x = l + frac * (r - l);
            float gap = Ui.dp(6);

            // the played part: a wave that eases into a straight line at both ends
            path.reset();
            float a = ampMax * amp;
            float step = Ui.dp(1);
            boolean started = false;
            for (float px = l; ; px += step) {
                if (px > x - gap) {
                    px = x - gap;
                }
                if (px < l) {
                    break;
                }
                float edge = Math.min(1f, Math.min(px - l, x - gap - px) / (waveLen / 2));
                float y = cy + a * Math.max(0f, edge) * (float) Math.sin(2 * Math.PI * (px - l + phase) / waveLen);
                if (!started) {
                    path.moveTo(px, y);
                    started = true;
                } else {
                    path.lineTo(px, y);
                }
                if (px >= x - gap) {
                    break;
                }
            }
            if (started) {
                c.drawPath(path, wave);
            }
            if (x + gap < r) {
                c.drawLine(x + gap, cy, r, cy, track);
            }
            // thumb: a short vertical bar
            float tw = Ui.dp(4);
            float th = Ui.dp(scrubbing ? 20 : 16);
            c.drawRoundRect(x - tw / 2, cy - th / 2, x + tw / 2, cy + th / 2, tw / 2, tw / 2, thumb);

            long pos = scrubbing ? (long) (scrubFrac * duration) : position();
            float base = getHeight() - Ui.dp(3);
            time.setTextAlign(Paint.Align.LEFT);
            c.drawText(format(Math.min(pos, duration)), l, base, time);
            time.setTextAlign(Paint.Align.RIGHT);
            c.drawText(format(duration), r, base, time);

            if (moving || amp != target) {
                postInvalidateOnAnimation();
            } else if (playing()) {
                postInvalidateDelayed(500);
            }
        }

        static String format(long ms) {
            long s = Math.max(0, ms / 1000);
            if (s >= 3600) {
                return String.format(java.util.Locale.ROOT, "%d:%02d:%02d", s / 3600, (s / 60) % 60, s % 60);
            }
            return String.format(java.util.Locale.ROOT, "%d:%02d", s / 60, s % 60);
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            if (!canSeek || mc == null) {
                return false;
            }
            float f = Math.max(0f, Math.min(1f, (e.getX() - left()) / (right() - left())));
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    getParent().requestDisallowInterceptTouchEvent(true);
                    scrubbing = true;
                    scrubFrac = f;
                    invalidate();
                    return true;
                case MotionEvent.ACTION_MOVE:
                    scrubFrac = f;
                    invalidate();
                    return true;
                case MotionEvent.ACTION_UP:
                    scrubbing = false;
                    seekTarget = (long) (f * duration);
                    seekAt = SystemClock.elapsedRealtime();
                    try {
                        mc.getTransportControls().seekTo(seekTarget);
                    } catch (Throwable ignored) {
                        seekTarget = -1;
                    }
                    lastFrame = 0;
                    invalidate();
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    scrubbing = false;
                    lastFrame = 0;
                    invalidate();
                    return true;
                default:
                    return true;
            }
        }
    }

    /** Thin live progress bar shown at the bottom of the compact media player. */
    static final class MiniProgress extends View {
        private final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private PlaybackState state;
        private long duration;

        MiniProgress(Context c) {
            super(c);
        }

        void bind(PlaybackState st, long duration, MediaColors col) {
            this.state = st;
            this.duration = duration;
            fill.setColor(col.text);
            track.setColor(Ui.alpha(col.text, 0.25f));
            setVisibility(duration > 0 ? VISIBLE : GONE);
            invalidate();
        }

        private boolean playing() {
            return state != null && state.getState() == PlaybackState.STATE_PLAYING;
        }

        private long position() {
            if (state == null) {
                return 0;
            }
            long pos = state.getPosition();
            if (playing() && state.getLastPositionUpdateTime() > 0) {
                pos += (long) ((SystemClock.elapsedRealtime() - state.getLastPositionUpdateTime()) * state.getPlaybackSpeed());
            }
            return pos;
        }

        @Override
        protected void onDraw(Canvas c) {
            if (duration <= 0 || getWidth() <= 0 || getHeight() <= 0) {
                return;
            }
            float w = getWidth();
            float h = getHeight();
            float r = h / 2f;
            c.drawRoundRect(0, 0, w, h, r, r, track);
            float frac = Math.max(0f, Math.min(1f, position() / (float) duration));
            float fw = Math.max(h, w * frac);
            c.drawRoundRect(0, 0, fw, h, r, r, fill);
            if (playing()) {
                postInvalidateDelayed(500);
            }
        }
    }

    /** Horizontal carousel of players, one page per media session, with swipe-to-dismiss. */
    static final class Pager extends ViewGroup {
        interface Listener {
            void onPage(int page);
        }

        interface DismissListener {
            void onDismiss(int page);
        }

        Listener listener;
        DismissListener onDismiss;
        private final int gap = Ui.dp(20);
        private final int slop;
        private int page;
        private float downX;
        private float downY;
        private int startScroll;
        private boolean dragging;
        private boolean singleDismiss;
        private boolean crossedThreshold;
        private VelocityTracker vt;
        private ValueAnimator anim;

        Pager(Context c) {
            super(c);
            setClipChildren(false);
            setClipToPadding(false);
            slop = ViewConfiguration.get(c).getScaledTouchSlop();
        }

        int page() {
            return page;
        }

        private int stride() {
            return getWidth() + gap;
        }

        void resetTransforms() {
            for (int i = 0; i < getChildCount(); i++) {
                View v = getChildAt(i);
                v.animate().cancel();
                v.setTranslationX(0f);
                v.setAlpha(1f);
            }
        }

        void setPage(int p, boolean animate) {
            int count = getChildCount();
            p = count == 0 ? 0 : Math.max(0, Math.min(count - 1, p));
            boolean changed = p != page;
            page = p;
            if (anim != null) {
                anim.cancel();
            }
            int target = p * stride();
            if (!animate || getWidth() == 0) {
                scrollTo(getWidth() == 0 ? 0 : target, 0);
                resetTransforms();
            } else {
                anim = ValueAnimator.ofInt(getScrollX(), target);
                anim.setDuration(280);
                anim.setInterpolator(new PathInterpolator(0.2f, 0f, 0f, 1f));
                anim.addUpdateListener(a -> {
                    scrollTo((int) a.getAnimatedValue(), 0);
                    updateEdgeFade();
                });
                anim.addListener(new AnimatorListenerAdapter() {
                    @Override
                    public void onAnimationEnd(Animator animation) {
                        resetTransforms();
                    }
                });
                anim.start();
            }
            if (changed && listener != null) {
                listener.onPage(p);
            }
        }

        private void updateEdgeFade() {
            int n = getChildCount();
            int w = getWidth();
            if (n < 2 || w <= 0) {
                return;
            }
            int s = getScrollX();
            int max = (n - 1) * stride();
            for (int i = 0; i < n; i++) {
                View v = getChildAt(i);
                if (i == 0 && s < 0) {
                    v.setAlpha(1f - 0.55f * Math.min(1f, -s / (float) w));
                } else if (i == n - 1 && s > max) {
                    v.setAlpha(1f - 0.55f * Math.min(1f, (s - max) / (float) w));
                } else {
                    v.setAlpha(1f);
                }
            }
        }

        @Override
        protected void onMeasure(int wSpec, int hSpec) {
            int w = MeasureSpec.getSize(wSpec);
            int h = 0;
            int cw = MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY);
            for (int i = 0; i < getChildCount(); i++) {
                View ch = getChildAt(i);
                ch.measure(cw, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
                h = Math.max(h, ch.getMeasuredHeight());
            }
            int ch = MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY);
            for (int i = 0; i < getChildCount(); i++) {
                View v = getChildAt(i);
                if (v.getMeasuredHeight() != h) {
                    v.measure(cw, ch);
                }
            }
            setMeasuredDimension(w, h);
        }

        @Override
        protected void onLayout(boolean changed, int l, int t, int r, int b) {
            int w = r - l;
            for (int i = 0; i < getChildCount(); i++) {
                View v = getChildAt(i);
                int x = i * (w + gap);
                v.layout(x, 0, x + w, v.getMeasuredHeight());
            }
            if (!dragging && (anim == null || !anim.isRunning())) {
                page = getChildCount() == 0 ? 0 : Math.max(0, Math.min(getChildCount() - 1, page));
                scrollTo(page * (w + gap), 0);
            }
        }

        @Override
        public boolean onInterceptTouchEvent(MotionEvent e) {
            if (getChildCount() == 0) {
                return false;
            }
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    begin(e);
                    return dragging;
                case MotionEvent.ACTION_MOVE:
                    track(e);
                    float dx = e.getRawX() - downX;
                    float dy = e.getRawY() - downY;
                    if (Math.abs(dx) > slop && Math.abs(dx) > Math.abs(dy) * 1.25f) {
                        startDrag(e);
                    }
                    return dragging;
                default:
                    return dragging;
            }
        }

        private void begin(MotionEvent e) {
            downX = e.getRawX();
            downY = e.getRawY();
            crossedThreshold = false;
            singleDismiss = getChildCount() == 1;
            dragging = anim != null && anim.isRunning();
            if (anim != null) {
                anim.cancel();
            }
            startScroll = getScrollX();
            if (vt != null) {
                vt.recycle();
            }
            vt = VelocityTracker.obtain();
            track(e);
            if (dragging) {
                getParent().requestDisallowInterceptTouchEvent(true);
            }
        }

        private void track(MotionEvent e) {
            if (vt != null) {
                MotionEvent copy = MotionEvent.obtain(e);
                copy.setLocation(e.getRawX(), e.getRawY());
                vt.addMovement(copy);
                copy.recycle();
            }
        }

        private void startDrag(MotionEvent e) {
            dragging = true;
            singleDismiss = getChildCount() == 1;
            downX = e.getRawX();
            startScroll = getScrollX();
            getParent().requestDisallowInterceptTouchEvent(true);
        }

        private void checkThreshold(boolean past) {
            if (past != crossedThreshold) {
                crossedThreshold = past;
                Ui.haptic(this, past ? HapticFeedbackConstants.GESTURE_THRESHOLD_ACTIVATE
                        : HapticFeedbackConstants.GESTURE_THRESHOLD_DEACTIVATE);
            }
        }

        private void finishDismiss(int targetPage, float dir) {
            int w = getWidth();
            View v = targetPage >= 0 && targetPage < getChildCount() ? getChildAt(targetPage) : null;
            if (v == null || w <= 0) {
                if (onDismiss != null) {
                    onDismiss.onDismiss(targetPage);
                }
                return;
            }
            v.animate().translationX(dir * (w + gap)).alpha(0f).setDuration(180)
                    .setInterpolator(new PathInterpolator(0.2f, 0f, 0f, 1f))
                    .withEndAction(() -> {
                        if (onDismiss != null) {
                            onDismiss.onDismiss(targetPage);
                        }
                    }).start();
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            if (getChildCount() == 0) {
                return false;
            }
            int w = getWidth();
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    begin(e);
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    track(e);
                    float dx = e.getRawX() - downX;
                    if (!dragging) {
                        if (Math.abs(dx) > slop && Math.abs(dx) > Math.abs(e.getRawY() - downY) * 1.25f) {
                            startDrag(e);
                            dx = 0;
                        } else {
                            return true;
                        }
                    }
                    if (singleDismiss && getChildCount() == 1) {
                        View v = getChildAt(0);
                        v.setTranslationX(dx);
                        v.setAlpha(1f - 0.55f * Math.min(1f, Math.abs(dx) / Math.max(1f, w)));
                        checkThreshold(Math.abs(dx) > w * 0.36f);
                        return true;
                    }
                    int max = (getChildCount() - 1) * stride();
                    float s = startScroll - dx;
                    float over = 0f;
                    if (s < 0) {
                        over = -s;
                    } else if (s > max) {
                        over = s - max;
                    }
                    scrollTo(Math.round(s), 0);
                    updateEdgeFade();
                    checkThreshold(over > w * 0.36f);
                    return true;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL: {
                    track(e);
                    float v = 0;
                    if (vt != null) {
                        vt.computeCurrentVelocity(1000);
                        v = vt.getXVelocity();
                        vt.recycle();
                        vt = null;
                    }
                    if (dragging) {
                        dragging = false;
                        if (singleDismiss && getChildCount() == 1) {
                            View ch = getChildAt(0);
                            float dx = ch.getTranslationX();
                            boolean out = onDismiss != null && (Math.abs(dx) > w * 0.36f
                                    || (Math.abs(v) > Ui.dp(550) && Math.signum(v) == Math.signum(dx) && Math.abs(dx) > Ui.dp(24)));
                            if (out) {
                                finishDismiss(0, Math.signum(dx == 0 ? v : dx));
                            } else {
                                ch.animate().translationX(0f).alpha(1f).setDuration(220)
                                        .setInterpolator(new PathInterpolator(0.2f, 0f, 0f, 1f)).start();
                            }
                            return true;
                        }
                        int max = (getChildCount() - 1) * stride();
                        int s = getScrollX();
                        if (onDismiss != null && s < 0 && (-s > w * 0.36f || (v > Ui.dp(650) && -s > Ui.dp(40)))) {
                            scrollTo(0, 0);
                            getChildAt(0).setTranslationX(-s);
                            finishDismiss(0, 1f);
                            return true;
                        }
                        if (onDismiss != null && s > max && (s - max > w * 0.36f || (v < -Ui.dp(650) && s - max > Ui.dp(40)))) {
                            int last = getChildCount() - 1;
                            scrollTo(max, 0);
                            getChildAt(last).setTranslationX(-(s - max));
                            finishDismiss(last, -1f);
                            return true;
                        }
                        float pos = s / (float) Math.max(1, stride());
                        int p;
                        if (Math.abs(v) > Ui.dp(400)) {
                            p = v < 0 ? (int) Math.floor(pos) + 1 : (int) Math.ceil(pos) - 1;
                        } else {
                            p = Math.round(pos);
                        }
                        setPage(p, true);
                    }
                    return true;
                }
                default:
                    return true;
            }
        }
    }
}
