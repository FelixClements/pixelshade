package app.pixelshade;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.ActivityOptions;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.PendingIntent;
import android.app.Person;
import android.app.RemoteInput;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.Icon;
import android.os.Bundle;
import android.os.Parcelable;
import android.provider.Settings;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.text.TextUtils;
import android.util.Log;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.PathInterpolator;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Builds Pixel-style notification cards with smooth in-place expand/collapse animations, swipe trays & inline guts. */
final class NotifViews {
    static final long SNOOZE_15M = 15 * 60_000L;
    static final long SNOOZE_1H = 60 * 60_000L;
    private static final PathInterpolator EMPHASIZED = new PathInterpolator(0.2f, 0f, 0f, 1f);

    static final class Item {
        StatusBarNotification sbn;
        NotificationListenerService.Ranking rank;
        boolean redact;
        boolean conversation;
    }

    static final class Group {
        String key;
        final List<Item> items = new ArrayList<>();
        boolean silent;
        boolean conversation;
    }

    private final Shade shade;
    private final Context c;
    private final Pal p;
    private final PackageManager pm;
    final Set<String> expanded = new HashSet<>();
    final Set<String> gutsKeys = new HashSet<>();
    private final Map<String, CharSequence> labels = new HashMap<>();

    NotifViews(Shade shade, Context c, Pal p) {
        this.shade = shade;
        this.c = c;
        this.p = p;
        this.pm = c.getPackageManager();
    }

    // ---- collecting ------------------------------------------------------------------------

    /** Groups in Pixel shade order: Conversations, Alerting, then Silent. Active media sessions are excluded. */
    List<Group> collect(NotifService ns, boolean locked, Set<String> mediaPackages) {
        List<Group> out = new ArrayList<>();
        if (ns == null) {
            return out;
        }
        StatusBarNotification[] active;
        NotificationListenerService.RankingMap map;
        try {
            active = ns.getActiveNotifications();
            map = ns.getCurrentRanking();
        } catch (Throwable t) {
            Log.w(Shell.TAG, "notifications unavailable", t);
            return out;
        }
        if (active == null) {
            return out;
        }
        boolean showOnLock = Settings.Secure.getInt(c.getContentResolver(), "lock_screen_show_notifications", 1) == 1;
        boolean allowPrivate = Settings.Secure.getInt(c.getContentResolver(), "lock_screen_allow_private_notifications", 1) == 1;
        if (locked && !showOnLock) {
            return out;
        }
        Map<String, StatusBarNotification> byKey = new HashMap<>();
        for (StatusBarNotification s : active) {
            byKey.put(s.getKey(), s);
        }
        Set<String> groupsWithChildren = new HashSet<>();
        for (StatusBarNotification s : active) {
            if (s.isGroup() && (s.getNotification().flags & Notification.FLAG_GROUP_SUMMARY) == 0) {
                groupsWithChildren.add(s.getGroupKey());
            }
        }
        LinkedHashMap<String, Group> groups = new LinkedHashMap<>();
        String[] order = map.getOrderedKeys();
        for (String key : order) {
            StatusBarNotification s = byKey.get(key);
            if (s == null) {
                continue;
            }
            Notification n = s.getNotification();
            NotificationListenerService.Ranking r = new NotificationListenerService.Ranking();
            map.getRanking(key, r);
            if (r.isSuspended()) {
                continue;
            }
            boolean summary = (n.flags & Notification.FLAG_GROUP_SUMMARY) != 0;
            if (summary && groupsWithChildren.contains(s.getGroupKey())) {
                continue;
            }
            if (n.extras.containsKey(Notification.EXTRA_MEDIA_SESSION) && mediaPackages.contains(s.getPackageName())) {
                continue;
            }
            Item it = new Item();
            it.sbn = s;
            it.rank = r;
            it.conversation = isConversation(s, r);
            if (locked) {
                int vis = r.getChannel() != null ? r.getChannel().getLockscreenVisibility() : NotificationListenerService.Ranking.VISIBILITY_NO_OVERRIDE;
                boolean channelPrivate = vis == Notification.VISIBILITY_PRIVATE;
                if (vis == NotificationListenerService.Ranking.VISIBILITY_NO_OVERRIDE) {
                    vis = n.visibility;
                }
                if (vis == Notification.VISIBILITY_SECRET) {
                    continue;
                }
                it.redact = (n.visibility == Notification.VISIBILITY_PRIVATE && !allowPrivate) || channelPrivate;
                if (sensitive(r)) {
                    it.redact = true;
                }
            }
            String gk = s.isGroup() ? s.getGroupKey() : s.getKey();
            Group g = groups.get(gk);
            if (g == null) {
                g = new Group();
                g.key = gk;
                g.silent = r.getImportance() <= android.app.NotificationManager.IMPORTANCE_LOW;
                g.conversation = it.conversation;
                groups.put(gk, g);
            } else if (it.conversation) {
                g.conversation = true;
            }
            g.items.add(it);
        }
        for (Group g : groups.values()) {
            if (!g.silent && g.conversation) {
                out.add(g);
            }
        }
        for (Group g : groups.values()) {
            if (!g.silent && !g.conversation) {
                out.add(g);
            }
        }
        for (Group g : groups.values()) {
            if (g.silent) {
                out.add(g);
            }
        }
        return out;
    }

    /** Lightweight fingerprint so background updates don't destroy views mid-interaction. */
    static String signature(List<Group> groups, boolean locked) {
        StringBuilder sb = new StringBuilder();
        sb.append(locked ? 'L' : 'U');
        for (Group g : groups) {
            sb.append('|').append(g.key).append(':').append(g.silent ? 'S' : g.conversation ? 'C' : 'A');
            for (Item it : g.items) {
                Notification n = it.sbn.getNotification();
                Bundle x = n.extras;
                sb.append(',').append(it.sbn.getKey())
                        .append('@').append(it.sbn.getPostTime())
                        .append('#').append(x.getCharSequence(Notification.EXTRA_TITLE))
                        .append('#').append(x.getCharSequence(Notification.EXTRA_TEXT))
                        .append('#').append(x.getInt(Notification.EXTRA_PROGRESS, -1));
            }
        }
        return sb.toString();
    }

    private static boolean isConversation(StatusBarNotification s, NotificationListenerService.Ranking r) {
        Notification n = s.getNotification();
        Bundle x = n.extras;
        if (Notification.MessagingStyle.class.getName().equals(x.getString(Notification.EXTRA_TEMPLATE))) {
            return true;
        }
        if (x.containsKey(Notification.EXTRA_MESSAGES)) {
            return true;
        }
        if (r != null && r.getChannel() != null && !TextUtils.isEmpty(r.getChannel().getConversationId())) {
            return true;
        }
        return Notification.CATEGORY_MESSAGE.equals(n.category) && !TextUtils.isEmpty(n.getShortcutId());
    }

    private static boolean sensitive(NotificationListenerService.Ranking r) {
        try {
            return (boolean) r.getClass().getMethod("hasSensitiveContent").invoke(r);
        } catch (Throwable t) {
            return false;
        }
    }

    // ---- building --------------------------------------------------------------------------

    CharSequence appName(String pkg) {
        CharSequence l = labels.get(pkg);
        if (l == null) {
            try {
                ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
                l = pm.getApplicationLabel(ai);
            } catch (PackageManager.NameNotFoundException e) {
                l = pkg;
            }
            labels.put(pkg, l);
        }
        return l;
    }

    static String ago(long when) {
        long d = (System.currentTimeMillis() - when) / 1000;
        if (d < 60) {
            return "now";
        }
        if (d < 3600) {
            return (d / 60) + "m";
        }
        if (d < 86400) {
            return (d / 3600) + "h";
        }
        return (d / 86400) + "d";
    }

    private static CharSequence str(Bundle b, String k) {
        CharSequence s = b.getCharSequence(k);
        return s == null ? null : s.toString().trim().isEmpty() ? null : s;
    }

    private View smallIcon(StatusBarNotification s) {
        FrameLayout f = new FrameLayout(c);
        Drawable d = null;
        try {
            Icon ic = s.getNotification().getSmallIcon();
            if (ic != null) {
                d = ic.loadDrawable(c);
            }
        } catch (Throwable ignored) {
        }
        if (d != null && !Ui.isMask(d)) {
            ImageView iv = new ImageView(c);
            iv.setImageDrawable(d);
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            Ui.roundClip(f, 16);
            f.addView(iv, new FrameLayout.LayoutParams(Ui.MATCH, Ui.MATCH));
            return f;
        }
        f.setBackground(Ui.oval(p.accent));
        ImageView iv = new ImageView(c);
        iv.setImageDrawable(d != null ? d : c.getDrawable(R.drawable.ic_bell));
        iv.setImageTintList(ColorStateList.valueOf(p.onAccent));
        f.addView(iv, new FrameLayout.LayoutParams(Ui.dp(18), Ui.dp(18), Gravity.CENTER));
        return f;
    }

    private View conversationAvatar(Item it) {
        Notification n = it.sbn.getNotification();
        Drawable av = conversationPhoto(n);
        if (av == null || it.redact) {
            return smallIcon(it.sbn);
        }
        FrameLayout wrap = new FrameLayout(c);
        ImageView photo = new ImageView(c);
        photo.setImageDrawable(av);
        photo.setScaleType(ImageView.ScaleType.CENTER_CROP);
        Ui.roundClip(photo, 20);
        wrap.addView(photo, new FrameLayout.LayoutParams(Ui.dp(36), Ui.dp(36), Gravity.TOP | Gravity.START));

        FrameLayout badge = new FrameLayout(c);
        GradientDrawable ring = Ui.oval(p.accent);
        ring.setStroke(Ui.dp(1.5f), p.card);
        badge.setBackground(ring);
        Drawable small = null;
        try {
            Icon ic = n.getSmallIcon();
            if (ic != null) {
                small = ic.loadDrawable(c);
            }
        } catch (Throwable ignored) {
        }
        ImageView biv = new ImageView(c);
        if (small != null && !Ui.isMask(small)) {
            biv.setImageDrawable(small);
            Ui.roundClip(badge, 8);
            badge.addView(biv, new FrameLayout.LayoutParams(Ui.MATCH, Ui.MATCH));
        } else {
            biv.setImageDrawable(small != null ? small : c.getDrawable(R.drawable.ic_bell));
            biv.setImageTintList(ColorStateList.valueOf(p.onAccent));
            badge.addView(biv, new FrameLayout.LayoutParams(Ui.dp(10), Ui.dp(10), Gravity.CENTER));
        }
        wrap.addView(badge, new FrameLayout.LayoutParams(Ui.dp(16), Ui.dp(16), Gravity.BOTTOM | Gravity.END));
        return wrap;
    }

    private Drawable conversationPhoto(Notification n) {
        Bundle x = n.extras;
        Parcelable[] msgs = x.getParcelableArray(Notification.EXTRA_MESSAGES, Parcelable.class);
        if (msgs != null && msgs.length > 0) {
            List<Notification.MessagingStyle.Message> ms = Notification.MessagingStyle.Message.getMessagesFromBundleArray(msgs);
            for (int i = ms.size() - 1; i >= 0; i--) {
                Person sender = ms.get(i).getSenderPerson();
                if (sender != null && sender.getIcon() != null) {
                    try {
                        Drawable d = sender.getIcon().loadDrawable(c);
                        if (d != null) {
                            return d;
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        return largeIcon(c, n);
    }

    private static Drawable largeIcon(Context c, Notification n) {
        try {
            Icon li = n.getLargeIcon();
            return li == null ? null : li.loadDrawable(c);
        } catch (Throwable t) {
            return null;
        }
    }

    private static int measureHeight(View v, int widthPx) {
        int w = widthPx > 0 ? widthPx : v.getWidth();
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        return v.getMeasuredHeight();
    }

    /** Builds a single card or a persistent expandable group container. */
    View card(Group g, boolean locked) {
        if (g.items.size() == 1) {
            return wrapSingle(g.items.get(0), locked, 24, 24);
        }
        return groupCard(g, locked);
    }

    private Widgets.SwipeCard wrapSingle(Item it, boolean locked, float topR, float botR) {
        Widgets.SwipeCard sc = new Widgets.SwipeCard(c, p);
        boolean clearable = it.sbn.isClearable();
        sc.dismissable = clearable;
        sc.onSettings = () -> openSettings(it);
        if (clearable) {
            sc.onSnooze = () -> snooze(it.sbn, SNOOZE_1H);
            sc.onDismiss = () -> cancelKeys(new String[]{it.sbn.getKey()});
        }
        sc.setContent(single(it, locked, topR, botR, sc));
        return sc;
    }

    /**
     * Single notification card that animates expand/collapse and inline long-press guts smoothly
     * in place without destroying sibling views.
     */
    private View single(Item it, boolean locked, float topR, float botR, Widgets.SwipeCard host) {
        StatusBarNotification s = it.sbn;
        Notification n = s.getNotification();
        boolean redact = it.redact;
        if (redact && n.publicVersion != null) {
            n = n.publicVersion;
        }
        final Notification dispN = n;
        final Bundle x = dispN.extras;
        final String key = s.getKey();

        LinearLayout card = Ui.column(c);
        card.setBackground(Ui.ripple(p.card, topR, botR, p.ripple));
        card.setPadding(Ui.dp(16), Ui.dp(13), Ui.dp(12), Ui.dp(13));
        card.setClipChildren(true);
        card.setClipToPadding(false);

        LinearLayout top = Ui.row(c);
        top.setGravity(Gravity.TOP);
        boolean useConvAv = it.conversation && !redact && conversationPhoto(dispN) != null;
        if (useConvAv) {
            top.addView(conversationAvatar(it), Ui.lp(Ui.dp(38), Ui.dp(38)));
        } else {
            top.addView(smallIcon(s), Ui.lp(Ui.dp(32), Ui.dp(32)));
        }

        LinearLayout col = Ui.column(c);
        LinearLayout.LayoutParams colLp = Ui.lp(0, Ui.WRAP, 1);
        colLp.leftMargin = Ui.dp(useConvAv ? 12 : 14);
        top.addView(col, colLp);

        String header = appName(s.getPackageName()).toString();
        CharSequence sub = str(x, Notification.EXTRA_SUB_TEXT);
        if (sub != null && !redact) {
            header += " • " + sub;
        }
        if (dispN.extras.getBoolean(Notification.EXTRA_SHOW_WHEN, true)) {
            header += " • " + ago(dispN.when > 0 ? dispN.when : s.getPostTime());
        }
        TextView h = Ui.line(c, 12, p.onCardVariant, 400);
        h.setText(header);
        col.addView(h);

        CharSequence title;
        if (redact && dispN == s.getNotification()) {
            title = appName(s.getPackageName());
        } else {
            title = str(x, Notification.EXTRA_CONVERSATION_TITLE);
            if (title == null) {
                title = str(x, Notification.EXTRA_TITLE_BIG);
            }
            if (title == null) {
                title = str(x, Notification.EXTRA_TITLE);
            }
        }
        if (title != null) {
            TextView t = Ui.line(c, 15, p.onCard, 500);
            t.setText(title);
            col.addView(t, Ui.lp(Ui.MATCH, Ui.WRAP, 0, Ui.dp(3), 0, 0));
        }

        LinearLayout bodyContainer = Ui.column(c);
        col.addView(bodyContainer, Ui.lp(Ui.MATCH, Ui.WRAP));

        int max = x.getInt(Notification.EXTRA_PROGRESS_MAX, 0);
        boolean indet = x.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE);
        if (!redact && (max > 0 || indet)) {
            ProgressBar pb = new ProgressBar(c, null, android.R.attr.progressBarStyleHorizontal);
            pb.setIndeterminate(indet);
            pb.setMax(Math.max(1, max));
            pb.setProgress(x.getInt(Notification.EXTRA_PROGRESS, 0));
            pb.setProgressTintList(ColorStateList.valueOf(p.accent));
            col.addView(pb, Ui.lp(Ui.MATCH, Ui.dp(6), 0, Ui.dp(8), Ui.dp(4), 0));
        }

        Drawable large = (redact || useConvAv) ? null : largeIcon(c, dispN);
        ImageView largeIv = null;
        if (large != null) {
            largeIv = new ImageView(c);
            largeIv.setImageDrawable(large);
            largeIv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            Ui.roundClip(largeIv, 12);
            LinearLayout.LayoutParams lp = Ui.lp(Ui.dp(40), Ui.dp(40));
            lp.leftMargin = Ui.dp(10);
            lp.topMargin = Ui.dp(4);
            top.addView(largeIv, lp);
        }
        final ImageView fLargeIv = largeIv;

        boolean expandable = !redact && (hasMore(x, dispN) || (dispN.actions != null && dispN.actions.length > 0));
        ImageView chev = null;
        if (expandable) {
            chev = Ui.icon(c, R.drawable.ic_expand, p.onCard);
            chev.setPadding(Ui.dp(6), Ui.dp(6), Ui.dp(6), Ui.dp(6));
            chev.setBackground(Ui.ripple(Ui.oval(Ui.alpha(p.onCard, 0.08f)), p.ripple));
            LinearLayout.LayoutParams lp = Ui.lp(Ui.dp(32), Ui.dp(32));
            lp.leftMargin = Ui.dp(8);
            top.addView(chev, lp);
        }
        final ImageView fChev = chev;
        card.addView(top);

        // Expandable extra detail (big picture + actions)
        LinearLayout detailBox = Ui.column(c);
        boolean hasDetail = false;
        if (!redact) {
            Bitmap pic = null;
            try {
                pic = x.getParcelable(Notification.EXTRA_PICTURE, Bitmap.class);
            } catch (Throwable ignored) {
            }
            Drawable picD = null;
            if (pic == null) {
                try {
                    Icon pi = x.getParcelable(Notification.EXTRA_PICTURE_ICON, Icon.class);
                    if (pi != null) {
                        picD = pi.loadDrawable(c);
                    }
                } catch (Throwable ignored) {
                }
            }
            if (pic != null || picD != null) {
                ImageView iv = new ImageView(c);
                if (pic != null) {
                    iv.setImageBitmap(pic);
                } else {
                    iv.setImageDrawable(picD);
                }
                iv.setAdjustViewBounds(true);
                iv.setMaxHeight(Ui.dp(220));
                iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                Ui.roundClip(iv, 16);
                detailBox.addView(iv, Ui.lp(Ui.MATCH, Ui.WRAP, Ui.dp(46), Ui.dp(10), Ui.dp(4), 0));
                hasDetail = true;
            }
            if (dispN.actions != null && dispN.actions.length > 0) {
                detailBox.addView(actions(s, dispN, locked), Ui.lp(Ui.MATCH, Ui.WRAP, Ui.dp(38), Ui.dp(8), 0, 0));
                hasDetail = true;
            }
        }
        final boolean fHasDetail = hasDetail;
        if (hasDetail) {
            card.addView(detailBox, Ui.lp(Ui.MATCH, Ui.WRAP));
        }

        // Inline long-press guts box
        LinearLayout gutsBox = Ui.column(c);
        card.addView(gutsBox, Ui.lp(Ui.MATCH, Ui.WRAP));

        final ValueAnimator[] cardAnim = {null};

        Runnable[] applyState = new Runnable[1];
        Runnable[] animateState = new Runnable[1];

        applyState[0] = () -> {
            boolean isExp = expanded.contains(key) && !redact;
            boolean showGuts = gutsKeys.contains(key);
            bindBodyLines(bodyContainer, s, dispN, redact, isExp);
            if (fLargeIv != null) {
                fLargeIv.setVisibility(isExpandedPicture(x, isExp) ? View.GONE : View.VISIBLE);
            }
            if (fHasDetail) {
                detailBox.setVisibility(isExp && !showGuts ? View.VISIBLE : View.GONE);
                detailBox.setAlpha(1f);
            }
            if (showGuts) {
                if (gutsBox.getChildCount() == 0) {
                    gutsBox.addView(inlineGuts(it, host, () -> {
                        gutsKeys.remove(key);
                        animateState[0].run();
                    }), Ui.lp(Ui.MATCH, Ui.WRAP, 0, Ui.dp(10), 0, 0));
                }
                gutsBox.setVisibility(View.VISIBLE);
                gutsBox.setAlpha(1f);
            } else {
                gutsBox.setVisibility(View.GONE);
            }
            if (fChev != null) {
                fChev.setRotation(isExp ? 180f : 0f);
            }
        };

        animateState[0] = () -> {
            int width = card.getWidth();
            if (width <= 0) {
                applyState[0].run();
                return;
            }
            if (cardAnim[0] != null) {
                cardAnim[0].cancel();
            }
            int startH = card.getHeight();
            boolean isExp = expanded.contains(key) && !redact;
            boolean showGuts = gutsKeys.contains(key);

            // Apply target content while keeping height locked to startH, then measure target height.
            bindBodyLines(bodyContainer, s, dispN, redact, isExp);
            if (fLargeIv != null) {
                fLargeIv.setVisibility(isExpandedPicture(x, isExp) ? View.GONE : View.VISIBLE);
            }
            boolean wantDetail = fHasDetail && isExp && !showGuts;
            if (fHasDetail) {
                detailBox.setVisibility(wantDetail ? View.VISIBLE : View.GONE);
            }
            if (showGuts) {
                if (gutsBox.getChildCount() == 0) {
                    gutsBox.addView(inlineGuts(it, host, () -> {
                        gutsKeys.remove(key);
                        animateState[0].run();
                    }), Ui.lp(Ui.MATCH, Ui.WRAP, 0, Ui.dp(10), 0, 0));
                }
                gutsBox.setVisibility(View.VISIBLE);
            } else {
                gutsBox.setVisibility(View.GONE);
            }

            ViewGroup.LayoutParams clp = card.getLayoutParams();
            clp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
            int endH = measureHeight(card, width);
            clp.height = startH;
            card.setLayoutParams(clp);

            if (fChev != null) {
                fChev.animate().rotation(isExp ? 180f : 0f).setDuration(320).setInterpolator(EMPHASIZED).start();
            }
            if (wantDetail) {
                detailBox.setAlpha(0f);
            }
            if (showGuts) {
                gutsBox.setAlpha(0f);
            }

            ValueAnimator a = ValueAnimator.ofFloat(0f, 1f);
            a.setDuration(320);
            a.setInterpolator(EMPHASIZED);
            a.addUpdateListener(an -> {
                float f = (float) an.getAnimatedValue();
                clp.height = Math.round(startH + (endH - startH) * f);
                card.setLayoutParams(clp);
                if (wantDetail) {
                    detailBox.setAlpha(Math.min(1f, Math.max(0f, (f - 0.12f) / 0.75f)));
                }
                if (showGuts) {
                    gutsBox.setAlpha(Math.min(1f, Math.max(0f, (f - 0.12f) / 0.75f)));
                }
            });
            a.addListener(new AnimatorListenerAdapter() {
                @Override
                public void onAnimationEnd(Animator animation) {
                    clp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
                    card.setLayoutParams(clp);
                    if (fHasDetail) {
                        detailBox.setAlpha(1f);
                    }
                    gutsBox.setAlpha(1f);
                    cardAnim[0] = null;
                }
            });
            cardAnim[0] = a;
            a.start();
        };

        applyState[0].run();

        if (fChev != null) {
            fChev.setOnClickListener(v -> {
                Ui.haptic(v, HapticFeedbackConstants.CLOCK_TICK);
                if (!expanded.add(key)) {
                    expanded.remove(key);
                }
                animateState[0].run();
            });
        }

        final Notification fn = s.getNotification();
        card.setOnClickListener(v -> {
            if (gutsKeys.remove(key)) {
                animateState[0].run();
                return;
            }
            open(s, fn.contentIntent, locked);
        });
        card.setOnLongClickListener(v -> {
            Ui.haptic(v, HapticFeedbackConstants.LONG_PRESS);
            if (!gutsKeys.add(key)) {
                gutsKeys.remove(key);
            }
            animateState[0].run();
            return true;
        });
        return card;
    }

    private void bindBodyLines(LinearLayout bodyContainer, StatusBarNotification s, Notification dispN, boolean redact, boolean isExpanded) {
        bodyContainer.removeAllViews();
        Bundle x = dispN.extras;
        CharSequence text = null;
        List<CharSequence> lines = new ArrayList<>();
        if (redact && dispN == s.getNotification()) {
            text = "Contents hidden";
        } else {
            text = str(x, Notification.EXTRA_TEXT);
            CharSequence big = str(x, Notification.EXTRA_BIG_TEXT);
            Parcelable[] msgs = x.getParcelableArray(Notification.EXTRA_MESSAGES, Parcelable.class);
            if (msgs != null && msgs.length > 0) {
                List<Notification.MessagingStyle.Message> ms = Notification.MessagingStyle.Message.getMessagesFromBundleArray(msgs);
                int from = Math.max(0, ms.size() - (isExpanded ? 6 : 1));
                for (int i = from; i < ms.size(); i++) {
                    Notification.MessagingStyle.Message m = ms.get(i);
                    CharSequence who = m.getSenderPerson() != null ? m.getSenderPerson().getName() : null;
                    boolean group = x.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION);
                    lines.add(who != null && (group || isExpanded) ? who + ": " + m.getText() : m.getText());
                }
            } else {
                CharSequence[] tl = x.getCharSequenceArray(Notification.EXTRA_TEXT_LINES);
                if (tl != null && isExpanded) {
                    for (CharSequence l : tl) {
                        lines.add(l);
                    }
                } else if (isExpanded && big != null) {
                    text = big;
                }
            }
        }
        if (!lines.isEmpty()) {
            for (CharSequence l : lines) {
                TextView t = Ui.text(c, 14, p.onCardVariant, 400);
                t.setText(l);
                t.setMaxLines(isExpanded ? 4 : 1);
                t.setEllipsize(TextUtils.TruncateAt.END);
                bodyContainer.addView(t, Ui.lp(Ui.MATCH, Ui.WRAP, 0, Ui.dp(2), 0, 0));
            }
        } else if (text != null) {
            TextView t = Ui.text(c, 14, p.onCardVariant, 400);
            t.setText(text);
            t.setMaxLines(isExpanded ? 12 : 1);
            t.setEllipsize(TextUtils.TruncateAt.END);
            bodyContainer.addView(t, Ui.lp(Ui.MATCH, Ui.WRAP, 0, Ui.dp(2), 0, 0));
        }
    }

    /** Inline Pixel-style notification controls revealed on long-press (Snooze / Settings / Done). */
    private View inlineGuts(Item it, Widgets.SwipeCard host, Runnable onDone) {
        LinearLayout box = Ui.column(c);
        box.setPadding(Ui.dp(12), Ui.dp(10), Ui.dp(12), Ui.dp(10));
        box.setBackground(Ui.rect(Ui.alpha(p.accent, 0.08f), 16));

        NotificationChannel ch = it.rank != null ? it.rank.getChannel() : null;
        String label = ch != null && !TextUtils.isEmpty(ch.getName())
                ? appName(it.sbn.getPackageName()) + " • " + ch.getName()
                : appName(it.sbn.getPackageName()).toString();
        TextView info = Ui.line(c, 12.5f, p.onCardVariant, 500);
        info.setText(label);
        box.addView(info, Ui.lp(Ui.MATCH, Ui.WRAP, 0, 0, 0, Ui.dp(8)));

        LinearLayout row = Ui.row(c);
        if (it.sbn.isClearable()) {
            row.addView(gutsBtn("Snooze 1h", false, v -> {
                Ui.haptic(v, HapticFeedbackConstants.CONFIRM);
                gutsKeys.remove(it.sbn.getKey());
                host.animateCollapse(() -> snooze(it.sbn, SNOOZE_1H));
            }), Ui.lp(Ui.WRAP, Ui.WRAP, 0, 0, Ui.dp(6), 0));
            row.addView(gutsBtn("15m", false, v -> {
                Ui.haptic(v, HapticFeedbackConstants.CONFIRM);
                gutsKeys.remove(it.sbn.getKey());
                host.animateCollapse(() -> snooze(it.sbn, SNOOZE_15M));
            }), Ui.lp(Ui.WRAP, Ui.WRAP, 0, 0, Ui.dp(6), 0));
        }
        row.addView(gutsBtn("Settings", false, v -> {
            Ui.haptic(v, HapticFeedbackConstants.CLOCK_TICK);
            gutsKeys.remove(it.sbn.getKey());
            openSettings(it);
        }), Ui.lp(Ui.WRAP, Ui.WRAP, 0, 0, Ui.dp(6), 0));
        row.addView(new View(c), Ui.lp(0, 1, 1));
        row.addView(gutsBtn("Done", true, v -> {
            Ui.haptic(v, HapticFeedbackConstants.CLOCK_TICK);
            onDone.run();
        }));
        box.addView(row);
        return box;
    }

    private TextView gutsBtn(String label, boolean primary, View.OnClickListener onClick) {
        TextView tv = Ui.line(c, 12.5f, primary ? p.onAccent : p.onCard, 500);
        tv.setText(label);
        tv.setPadding(Ui.dp(12), Ui.dp(7), Ui.dp(12), Ui.dp(7));
        tv.setBackground(Ui.ripple(primary ? p.accent : Ui.alpha(p.onCard, 0.08f), 16, p.ripple));
        tv.setClickable(true);
        tv.setOnClickListener(onClick);
        return tv;
    }

    private static boolean isExpandedPicture(Bundle x, boolean expanded) {
        return expanded && (x.containsKey(Notification.EXTRA_PICTURE) || x.containsKey(Notification.EXTRA_PICTURE_ICON));
    }

    private static boolean hasMore(Bundle x, Notification n) {
        if (x.containsKey(Notification.EXTRA_PICTURE) || x.containsKey(Notification.EXTRA_PICTURE_ICON)) {
            return true;
        }
        if (x.getCharSequenceArray(Notification.EXTRA_TEXT_LINES) != null) {
            return true;
        }
        Parcelable[] msgs = x.getParcelableArray(Notification.EXTRA_MESSAGES, Parcelable.class);
        if (msgs != null && msgs.length > 1) {
            return true;
        }
        CharSequence big = x.getCharSequence(Notification.EXTRA_BIG_TEXT);
        CharSequence text = x.getCharSequence(Notification.EXTRA_TEXT);
        if (big != null && (text == null || big.length() > text.length())) {
            return true;
        }
        return text != null && text.length() > 40;
    }

    private View actions(StatusBarNotification s, Notification n, boolean locked) {
        LinearLayout wrap = Ui.column(c);
        LinearLayout row = Ui.row(c);
        wrap.addView(row);
        for (Notification.Action a : n.actions) {
            if (a.title == null || a.actionIntent == null) {
                continue;
            }
            TextView b = Ui.line(c, 14, p.accent, 500);
            b.setText(a.title);
            b.setGravity(Gravity.CENTER);
            b.setPadding(Ui.dp(14), Ui.dp(10), Ui.dp(14), Ui.dp(10));
            b.setBackground(Ui.ripple(Ui.alpha(p.accent, 0.10f), 20, p.ripple));
            LinearLayout.LayoutParams lp = Ui.lp(Ui.WRAP, Ui.WRAP);
            lp.rightMargin = Ui.dp(8);
            row.addView(b, lp);
            RemoteInput[] inputs = a.getRemoteInputs();
            RemoteInput free = null;
            if (inputs != null) {
                for (RemoteInput ri : inputs) {
                    if (ri.getAllowFreeFormInput()) {
                        free = ri;
                    }
                }
            }
            final RemoteInput fr = free;
            b.setOnClickListener(v -> {
                Ui.haptic(v, HapticFeedbackConstants.CLOCK_TICK);
                if (fr != null) {
                    if (locked) {
                        shade.unlockThen(() -> {
                        });
                        return;
                    }
                    showReply(wrap, s, a, fr);
                } else {
                    shade.closeThen(locked, () -> send(a.actionIntent, null));
                }
            });
        }
        return wrap;
    }

    private void showReply(LinearLayout wrap, StatusBarNotification s, Notification.Action a, RemoteInput ri) {
        if (wrap.getChildCount() > 1) {
            return;
        }
        LinearLayout box = Ui.row(c);
        box.setBackground(Ui.rect(Ui.alpha(p.accent, 0.12f), 24));
        box.setPadding(Ui.dp(16), 0, Ui.dp(4), 0);
        EditText et = new EditText(c);
        et.setHint(ri.getLabel() != null ? ri.getLabel() : "Reply");
        et.setTextColor(p.onCard);
        et.setHintTextColor(p.onCardVariant);
        et.setBackground(null);
        et.setTextSize(15);
        et.setSingleLine(false);
        et.setMaxLines(4);
        et.setImeOptions(EditorInfo.IME_ACTION_SEND);
        box.addView(et, Ui.lp(0, Ui.WRAP, 1));
        ImageView send = Ui.iconButton(c, R.drawable.ic_send, p.accent, 0, p.ripple);
        box.addView(send, Ui.lp(Ui.dp(48), Ui.dp(48)));
        Runnable go = () -> {
            String msg = et.getText().toString().trim();
            if (msg.isEmpty()) {
                return;
            }
            Ui.haptic(send, HapticFeedbackConstants.CONFIRM);
            Intent fill = new Intent();
            Bundle res = new Bundle();
            res.putCharSequence(ri.getResultKey(), msg);
            RemoteInput.addResultsToIntent(new RemoteInput[]{ri}, fill, res);
            RemoteInput.setResultsSource(fill, RemoteInput.SOURCE_FREE_FORM_INPUT);
            send(a.actionIntent, fill);
            et.setText("");
            et.setHint("Sent");
            c.getSystemService(InputMethodManager.class).hideSoftInputFromWindow(et.getWindowToken(), 0);
        };
        send.setOnClickListener(v -> go.run());
        et.setOnEditorActionListener((v, id, ev) -> {
            if (id == EditorInfo.IME_ACTION_SEND || (ev != null && ev.getKeyCode() == KeyEvent.KEYCODE_ENTER)) {
                go.run();
                return true;
            }
            return false;
        });
        wrap.addView(box, Ui.lp(Ui.MATCH, Ui.WRAP, 0, Ui.dp(8), Ui.dp(4), 0));
        et.requestFocus();
        et.postDelayed(() -> c.getSystemService(InputMethodManager.class).showSoftInput(et, 0), 100);
    }

    /**
     * Persistent notification group container: smoothly morphs in-place between a compact preview
     * card and individually swipeable expanded child cards with rotating chevron and corner morph.
     */
    private View groupCard(Group g, boolean locked) {
        Item first = g.items.get(0);
        String key = g.key;
        boolean initiallyExpanded = expanded.contains(key);

        LinearLayout root = Ui.column(c);
        root.setClipChildren(false);
        root.setClipToPadding(false);

        boolean clearable = false;
        for (Item it : g.items) {
            clearable |= it.sbn.isClearable();
        }
        Widgets.SwipeCard groupSwipe = new Widgets.SwipeCard(c, p);
        groupSwipe.dismissable = clearable;
        groupSwipe.onSettings = () -> openSettings(first);
        if (clearable) {
            groupSwipe.onSnooze = () -> snoozeGroup(g, SNOOZE_1H);
            groupSwipe.onDismiss = () -> cancelGroup(g);
        }
        groupSwipe.setSwipeEnabled(!initiallyExpanded);

        GradientDrawable headerBg = Ui.rect(p.card, 24, initiallyExpanded ? 8 : 24);
        LinearLayout headerCard = Ui.column(c);
        headerCard.setBackground(Ui.ripple(headerBg, p.ripple));
        headerCard.setPadding(Ui.dp(16), Ui.dp(12), Ui.dp(12), Ui.dp(10));
        headerCard.setClipChildren(true);

        LinearLayout top = Ui.row(c);
        top.addView(smallIcon(first.sbn), Ui.lp(Ui.dp(32), Ui.dp(32)));
        TextView h = Ui.line(c, 13.5f, p.onCardVariant, 500);
        h.setText(appName(first.sbn.getPackageName()) + "  •  " + g.items.size());
        LinearLayout.LayoutParams hl = Ui.lp(0, Ui.WRAP, 1);
        hl.leftMargin = Ui.dp(14);
        top.addView(h, hl);
        ImageView chev = Ui.icon(c, R.drawable.ic_expand, p.onCard);
        chev.setPadding(Ui.dp(6), Ui.dp(6), Ui.dp(6), Ui.dp(6));
        chev.setRotation(initiallyExpanded ? 180f : 0f);
        chev.setBackground(Ui.ripple(Ui.oval(Ui.alpha(p.onCard, 0.08f)), p.ripple));
        top.addView(chev, Ui.lp(Ui.dp(32), Ui.dp(32)));
        headerCard.addView(top);

        // Compact preview rows (collapsed state)
        LinearLayout previewBox = Ui.column(c);
        previewBox.setClipChildren(true);
        int shown = Math.min(2, g.items.size());
        for (int i = 0; i < shown; i++) {
            Item it = g.items.get(i);
            Notification n = it.sbn.getNotification();
            LinearLayout row = Ui.column(c);
            row.setPadding(Ui.dp(46), Ui.dp(6), Ui.dp(8), Ui.dp(4));
            CharSequence title;
            CharSequence text;
            if (it.redact) {
                title = "Contents hidden";
                text = null;
            } else {
                title = str(n.extras, Notification.EXTRA_TITLE);
                text = str(n.extras, Notification.EXTRA_TEXT);
            }
            LinearLayout tr = Ui.row(c);
            TextView t = Ui.line(c, 14, p.onCard, 500);
            t.setText(title != null ? title : appName(it.sbn.getPackageName()));
            tr.addView(t, Ui.lp(0, Ui.WRAP, 1));
            TextView when = Ui.line(c, 12, p.onCardVariant, 400);
            when.setText(ago(n.when > 0 ? n.when : it.sbn.getPostTime()));
            tr.addView(when);
            row.addView(tr);
            if (text != null) {
                TextView tv = Ui.text(c, 13.5f, p.onCardVariant, 400);
                tv.setText(text);
                tv.setMaxLines(1);
                tv.setEllipsize(TextUtils.TruncateAt.END);
                row.addView(tv, Ui.lp(Ui.MATCH, Ui.WRAP, 0, Ui.dp(2), 0, 0));
            }
            previewBox.addView(row);
        }
        if (g.items.size() > shown) {
            TextView more = Ui.line(c, 13, p.accent, 500);
            more.setText("+" + (g.items.size() - shown) + " more");
            more.setPadding(Ui.dp(46), Ui.dp(4), 0, Ui.dp(4));
            previewBox.addView(more);
        }
        previewBox.setVisibility(initiallyExpanded ? View.GONE : View.VISIBLE);
        headerCard.addView(previewBox, Ui.lp(Ui.MATCH, Ui.WRAP));

        groupSwipe.setContent(headerCard);
        root.addView(groupSwipe, Ui.lp(Ui.MATCH, Ui.WRAP));

        // Expanded individually swipeable child cards
        LinearLayout childrenBox = Ui.column(c);
        childrenBox.setClipChildren(false);
        childrenBox.setClipToPadding(false);
        Runnable populateChildren = () -> {
            if (childrenBox.getChildCount() > 0) {
                return;
            }
            for (int i = 0; i < g.items.size(); i++) {
                boolean last = i == g.items.size() - 1;
                View child = wrapSingle(g.items.get(i), locked, 8, last ? 24 : 8);
                childrenBox.addView(child, Ui.lp(Ui.MATCH, Ui.WRAP, 0, 0, 0, last ? 0 : Ui.dp(3)));
            }
        };
        if (initiallyExpanded) {
            populateChildren.run();
            childrenBox.setVisibility(View.VISIBLE);
        } else {
            childrenBox.setVisibility(View.GONE);
        }
        root.addView(childrenBox, Ui.lp(Ui.MATCH, Ui.WRAP, 0, initiallyExpanded ? Ui.dp(3) : 0, 0, 0));

        final ValueAnimator[] anim = {null};
        final float[] progress = {initiallyExpanded ? 1f : 0f};

        Runnable toggle = () -> {
            Ui.haptic(headerCard, HapticFeedbackConstants.CLOCK_TICK);
            boolean expand = !expanded.contains(key);
            if (expand) {
                expanded.add(key);
            } else {
                expanded.remove(key);
            }
            if (anim[0] != null) {
                anim[0].cancel();
            }
            populateChildren.run();
            groupSwipe.setSwipeEnabled(false);

            int width = root.getWidth();
            int innerW = Math.max(1, width - headerCard.getPaddingLeft() - headerCard.getPaddingRight());
            if (width <= 0) {
                progress[0] = expand ? 1f : 0f;
                previewBox.setVisibility(expand ? View.GONE : View.VISIBLE);
                childrenBox.setVisibility(expand ? View.VISIBLE : View.GONE);
                chev.setRotation(expand ? 180f : 0f);
                groupSwipe.setSwipeEnabled(!expand);
                return;
            }

            // Capture current and target heights cleanly so mid-flight reversals are seamless.
            LinearLayout.LayoutParams plp = (LinearLayout.LayoutParams) previewBox.getLayoutParams();
            LinearLayout.LayoutParams clp = (LinearLayout.LayoutParams) childrenBox.getLayoutParams();

            int prevStartH = previewBox.getVisibility() == View.VISIBLE ? previewBox.getHeight() : 0;
            int childStartH = childrenBox.getVisibility() == View.VISIBLE ? childrenBox.getHeight() : 0;

            previewBox.setVisibility(View.VISIBLE);
            plp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
            int prevFullH = measureHeight(previewBox, innerW);

            childrenBox.setVisibility(View.VISIBLE);
            clp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
            int childFullH = measureHeight(childrenBox, width);

            int prevEndH = expand ? 0 : prevFullH;
            int childEndH = expand ? childFullH : 0;

            plp.height = prevStartH;
            previewBox.setLayoutParams(plp);
            clp.height = childStartH;
            childrenBox.setLayoutParams(clp);
            childrenBox.setClipChildren(true);

            float startP = progress[0];
            float endP = expand ? 1f : 0f;
            float topRad = Ui.dp(24);
            float gapPx = Ui.dp(3);

            ValueAnimator a = ValueAnimator.ofFloat(0f, 1f);
            a.setDuration(340);
            a.setInterpolator(EMPHASIZED);
            a.addUpdateListener(an -> {
                float t = (float) an.getAnimatedValue();
                float pNow = startP + (endP - startP) * t;
                progress[0] = pNow;

                chev.setRotation(180f * pNow);
                float botRad = Ui.dp(24f - 16f * pNow);
                headerBg.setCornerRadii(new float[]{topRad, topRad, topRad, topRad, botRad, botRad, botRad, botRad});

                plp.height = Math.round(prevStartH + (prevEndH - prevStartH) * t);
                previewBox.setAlpha(Math.max(0f, Math.min(1f, 1f - pNow * 2.2f)));
                previewBox.setLayoutParams(plp);

                clp.height = Math.round(childStartH + (childEndH - childStartH) * t);
                clp.topMargin = Math.round(gapPx * pNow);
                childrenBox.setAlpha(Math.max(0f, Math.min(1f, pNow * 2.2f)));
                childrenBox.setLayoutParams(clp);
            });
            a.addListener(new AnimatorListenerAdapter() {
                boolean cancelled;

                @Override
                public void onAnimationCancel(Animator animation) {
                    cancelled = true;
                }

                @Override
                public void onAnimationEnd(Animator animation) {
                    if (cancelled) {
                        return;
                    }
                    progress[0] = endP;
                    if (expand) {
                        previewBox.setVisibility(View.GONE);
                        plp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
                        previewBox.setAlpha(1f);
                        previewBox.setLayoutParams(plp);

                        clp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
                        clp.topMargin = Ui.dp(3);
                        childrenBox.setAlpha(1f);
                        childrenBox.setClipChildren(false);
                        childrenBox.setLayoutParams(clp);
                    } else {
                        childrenBox.setVisibility(View.GONE);
                        clp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
                        clp.topMargin = 0;
                        childrenBox.setAlpha(1f);
                        childrenBox.setClipChildren(false);
                        childrenBox.setLayoutParams(clp);

                        plp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
                        previewBox.setAlpha(1f);
                        previewBox.setLayoutParams(plp);
                        groupSwipe.setSwipeEnabled(true);
                    }
                    anim[0] = null;
                }
            });
            anim[0] = a;
            a.start();
        };

        headerCard.setOnClickListener(v -> toggle.run());
        chev.setOnClickListener(v -> toggle.run());
        return root;
    }

    // ---- actions ---------------------------------------------------------------------------

    private void cancelKeys(String[] keys) {
        NotifService ns = NotifService.instance;
        if (ns != null && keys.length > 0) {
            try {
                ns.cancelNotifications(keys);
            } catch (Throwable t) {
                Log.w(Shell.TAG, "cancel", t);
            }
        }
    }

    private void cancelGroup(Group g) {
        List<String> keys = new ArrayList<>();
        for (Item it : g.items) {
            if (it.sbn.isClearable()) {
                keys.add(it.sbn.getKey());
            }
        }
        cancelKeys(keys.toArray(new String[0]));
    }

    private void snooze(StatusBarNotification s, long durationMs) {
        NotifService ns = NotifService.instance;
        if (ns != null) {
            try {
                ns.snoozeNotification(s.getKey(), durationMs);
            } catch (Throwable t) {
                Log.w(Shell.TAG, "snooze", t);
            }
        }
    }

    private void snoozeGroup(Group g, long durationMs) {
        for (Item it : g.items) {
            if (it.sbn.isClearable()) {
                snooze(it.sbn, durationMs);
            }
        }
    }

    private void openSettings(Item it) {
        NotificationChannel ch = it.rank != null ? it.rank.getChannel() : null;
        Intent i;
        if (ch != null && !TextUtils.isEmpty(ch.getId())) {
            i = new Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, it.sbn.getPackageName())
                    .putExtra(Settings.EXTRA_CHANNEL_ID, ch.getId());
        } else {
            i = new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, it.sbn.getPackageName());
        }
        shade.startUnlocked(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }

    private void open(StatusBarNotification s, PendingIntent pi, boolean locked) {
        if (pi == null) {
            return;
        }
        shade.closeThen(locked, () -> {
            send(pi, null);
            if ((s.getNotification().flags & Notification.FLAG_AUTO_CANCEL) != 0) {
                NotifService ns = NotifService.instance;
                if (ns != null) {
                    try {
                        ns.cancelNotification(s.getKey());
                    } catch (Throwable ignored) {
                    }
                }
            }
        });
    }

    @SuppressWarnings("deprecation")
    static Bundle balOptions() {
        ActivityOptions o = ActivityOptions.makeBasic();
        o.setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED);
        return o.toBundle();
    }

    void send(PendingIntent pi, Intent fill) {
        try {
            pi.send(c, 0, fill, null, null, null, balOptions());
        } catch (Throwable t) {
            Log.w(Shell.TAG, "send failed", t);
        }
    }
}
