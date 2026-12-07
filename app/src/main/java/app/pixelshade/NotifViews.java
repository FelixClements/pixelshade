package app.pixelshade;

import android.app.ActivityOptions;
import android.app.Notification;
import android.app.PendingIntent;
import android.app.RemoteInput;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.os.Bundle;
import android.os.Parcelable;
import android.provider.Settings;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.text.TextUtils;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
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

/** Builds Pixel-style notification cards from the active notifications. */
final class NotifViews {
    static final class Item {
        StatusBarNotification sbn;
        NotificationListenerService.Ranking rank;
        boolean redact;
    }

    static final class Group {
        String key;
        final List<Item> items = new ArrayList<>();
        boolean silent;
    }

    private final Shade shade;
    private final Context c;
    private final Pal p;
    private final PackageManager pm;
    final Set<String> expanded = new HashSet<>();
    private final Map<String, CharSequence> labels = new HashMap<>();

    NotifViews(Shade shade, Context c, Pal p) {
        this.shade = shade;
        this.c = c;
        this.p = p;
        this.pm = c.getPackageManager();
    }

    // ---- collecting ------------------------------------------------------------------------

    /** Groups in shade order: alerting first, then silent. Media with a session is left out. */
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
        // Which groups have real children (then their summary is hidden).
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
                groups.put(gk, g);
            }
            g.items.add(it);
        }
        for (Group g : groups.values()) {
            if (!g.silent) {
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

    /** Android 15 marks notifications with one-time codes and similar as sensitive. */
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
        f.setBackground(Ui.oval(p.accent));
        ImageView iv = new ImageView(c);
        Drawable d = null;
        try {
            Icon ic = s.getNotification().getSmallIcon();
            if (ic != null) {
                d = ic.loadDrawable(c);
            }
        } catch (Throwable ignored) {
        }
        if (d == null) {
            d = c.getDrawable(R.drawable.ic_bell);
        }
        iv.setImageDrawable(d);
        iv.setImageTintList(ColorStateList.valueOf(p.onAccent));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(Ui.dp(18), Ui.dp(18), Gravity.CENTER);
        f.addView(iv, lp);
        return f;
    }

    private static Drawable largeIcon(Context c, Notification n) {
        try {
            Icon li = n.getLargeIcon();
            return li == null ? null : li.loadDrawable(c);
        } catch (Throwable t) {
            return null;
        }
    }

    /** The whole card (single notification or a stack from one group). */
    View card(Group g, boolean locked) {
        Widgets.SwipeCard sc = new Widgets.SwipeCard(c);
        boolean clearable = false;
        for (Item it : g.items) {
            clearable |= it.sbn.isClearable();
        }
        sc.dismissable = clearable;
        sc.onDismiss = () -> {
            NotifService ns = NotifService.instance;
            if (ns != null) {
                List<String> keys = new ArrayList<>();
                for (Item it : g.items) {
                    if (it.sbn.isClearable()) {
                        keys.add(it.sbn.getKey());
                    }
                }
                try {
                    ns.cancelNotifications(keys.toArray(new String[0]));
                } catch (Throwable t) {
                    Log.w(Shell.TAG, "cancel", t);
                }
            }
            sc.setVisibility(View.GONE);
        };
        View inner = g.items.size() == 1 ? single(g.items.get(0), locked) : stack(g, locked);
        sc.addView(inner);
        return sc;
    }

    private View single(Item it, boolean locked) {
        StatusBarNotification s = it.sbn;
        Notification n = s.getNotification();
        boolean redact = it.redact;
        if (redact && n.publicVersion != null) {
            n = n.publicVersion;
        }
        Bundle x = n.extras;
        String key = s.getKey();
        boolean isExpanded = expanded.contains(key) && !redact;

        LinearLayout card = Ui.column(c);
        card.setBackground(Ui.ripple(p.card, 24, p.ripple));
        card.setPadding(Ui.dp(16), Ui.dp(14), Ui.dp(12), Ui.dp(14));

        LinearLayout top = Ui.row(c);
        top.setGravity(Gravity.TOP);
        top.addView(smallIcon(s), Ui.lp(Ui.dp(32), Ui.dp(32)));

        LinearLayout col = Ui.column(c);
        LinearLayout.LayoutParams colLp = Ui.lp(0, Ui.WRAP, 1);
        colLp.leftMargin = Ui.dp(14);
        top.addView(col, colLp);

        String header = appName(s.getPackageName()).toString();
        CharSequence sub = str(x, Notification.EXTRA_SUB_TEXT);
        if (sub != null && !redact) {
            header += " • " + sub;
        }
        if (n.extras.getBoolean(Notification.EXTRA_SHOW_WHEN, true)) {
            header += " • " + ago(n.when > 0 ? n.when : s.getPostTime());
        }
        TextView h = Ui.line(c, 12, p.onCardVariant, 400);
        h.setText(header);
        col.addView(h);

        CharSequence title;
        CharSequence text;
        List<CharSequence> lines = new ArrayList<>();
        if (redact && n == s.getNotification()) {
            title = appName(s.getPackageName());
            text = "Contents hidden";
        } else {
            title = str(x, Notification.EXTRA_CONVERSATION_TITLE);
            if (title == null) {
                title = str(x, Notification.EXTRA_TITLE_BIG);
            }
            if (title == null) {
                title = str(x, Notification.EXTRA_TITLE);
            }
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
                if (title == null) {
                    title = str(x, Notification.EXTRA_TITLE);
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
        if (title != null) {
            TextView t = Ui.line(c, 15, p.onCard, 500);
            t.setText(title);
            col.addView(t, Ui.lp(Ui.MATCH, Ui.WRAP, 0, Ui.dp(4), 0, 0));
        }
        if (!lines.isEmpty()) {
            for (CharSequence l : lines) {
                TextView t = Ui.text(c, 14, p.onCardVariant, 400);
                t.setText(l);
                t.setMaxLines(isExpanded ? 4 : 1);
                t.setEllipsize(TextUtils.TruncateAt.END);
                col.addView(t, Ui.lp(Ui.MATCH, Ui.WRAP, 0, Ui.dp(3), 0, 0));
            }
        } else if (text != null) {
            TextView t = Ui.text(c, 14, p.onCardVariant, 400);
            t.setText(text);
            t.setMaxLines(isExpanded ? 12 : 1);
            t.setEllipsize(TextUtils.TruncateAt.END);
            col.addView(t, Ui.lp(Ui.MATCH, Ui.WRAP, 0, Ui.dp(3), 0, 0));
        }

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

        Drawable large = redact ? null : largeIcon(c, n);
        if (large != null && !isExpandedPicture(x, isExpanded)) {
            ImageView li = new ImageView(c);
            li.setImageDrawable(large);
            li.setScaleType(ImageView.ScaleType.CENTER_CROP);
            Ui.roundClip(li, 12);
            LinearLayout.LayoutParams lp = Ui.lp(Ui.dp(40), Ui.dp(40));
            lp.leftMargin = Ui.dp(10);
            lp.topMargin = Ui.dp(4);
            top.addView(li, lp);
        }

        boolean expandable = !redact && (hasMore(x, n) || (n.actions != null && n.actions.length > 0));
        if (expandable) {
            ImageView chev = Ui.icon(c, R.drawable.ic_expand, p.onCard);
            chev.setPadding(Ui.dp(6), Ui.dp(6), Ui.dp(6), Ui.dp(6));
            chev.setRotation(isExpanded ? 180 : 0);
            chev.setBackground(Ui.ripple(Ui.oval(Ui.alpha(p.onCard, 0.08f)), p.ripple));
            chev.setOnClickListener(v -> {
                if (!expanded.add(key)) {
                    expanded.remove(key);
                }
                shade.refreshNotifications();
            });
            LinearLayout.LayoutParams lp = Ui.lp(Ui.dp(32), Ui.dp(32));
            lp.leftMargin = Ui.dp(8);
            top.addView(chev, lp);
        }
        card.addView(top);

        if (isExpanded) {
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
                card.addView(iv, Ui.lp(Ui.MATCH, Ui.WRAP, Ui.dp(46), Ui.dp(10), Ui.dp(4), 0));
            }
            if (n.actions != null && n.actions.length > 0) {
                card.addView(actions(s, n, locked), Ui.lp(Ui.MATCH, Ui.WRAP, Ui.dp(38), Ui.dp(8), 0, 0));
            }
        }

        final Notification fn = s.getNotification();
        card.setOnClickListener(v -> open(s, fn.contentIntent, locked));
        card.setOnLongClickListener(v -> {
            shade.startUnlocked(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, s.getPackageName())
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            return true;
        });
        return card;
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
            Intent fill = new Intent();
            Bundle res = new Bundle();
            res.putCharSequence(ri.getResultKey(), msg);
            RemoteInput.addResultsToIntent(new RemoteInput[]{ri}, fill, res);
            RemoteInput.setResultsSource(fill, RemoteInput.SOURCE_FREE_FORM_INPUT);
            sendBroadcastStyle(a.actionIntent, fill);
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

    /** A stack of notifications from one app group. */
    private View stack(Group g, boolean locked) {
        Item first = g.items.get(0);
        String key = g.key;
        boolean isExpanded = expanded.contains(key);
        LinearLayout card = Ui.column(c);
        card.setBackground(Ui.rect(p.card, 24));
        card.setPadding(Ui.dp(16), Ui.dp(14), Ui.dp(12), Ui.dp(8));

        LinearLayout top = Ui.row(c);
        top.addView(smallIcon(first.sbn), Ui.lp(Ui.dp(32), Ui.dp(32)));
        TextView h = Ui.line(c, 13, p.onCardVariant, 500);
        h.setText(appName(first.sbn.getPackageName()) + "  •  " + g.items.size());
        LinearLayout.LayoutParams hl = Ui.lp(0, Ui.WRAP, 1);
        hl.leftMargin = Ui.dp(14);
        top.addView(h, hl);
        ImageView chev = Ui.icon(c, R.drawable.ic_expand, p.onCard);
        chev.setPadding(Ui.dp(6), Ui.dp(6), Ui.dp(6), Ui.dp(6));
        chev.setRotation(isExpanded ? 180 : 0);
        chev.setBackground(Ui.ripple(Ui.oval(Ui.alpha(p.onCard, 0.08f)), p.ripple));
        top.addView(chev, Ui.lp(Ui.dp(32), Ui.dp(32)));
        Runnable toggle = () -> {
            if (!expanded.add(key)) {
                expanded.remove(key);
            }
            shade.refreshNotifications();
        };
        chev.setOnClickListener(v -> toggle.run());
        top.setOnClickListener(v -> toggle.run());
        card.addView(top);

        int shown = isExpanded ? g.items.size() : Math.min(2, g.items.size());
        for (int i = 0; i < shown; i++) {
            Item it = g.items.get(i);
            Notification n = it.sbn.getNotification();
            LinearLayout row = Ui.column(c);
            row.setPadding(Ui.dp(46), Ui.dp(8), Ui.dp(8), Ui.dp(8));
            row.setBackground(Ui.ripple(Ui.rect(0, 12), p.ripple));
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
                TextView tv = Ui.text(c, 14, p.onCardVariant, 400);
                tv.setText(text);
                tv.setMaxLines(isExpanded ? 3 : 1);
                tv.setEllipsize(TextUtils.TruncateAt.END);
                row.addView(tv, Ui.lp(Ui.MATCH, Ui.WRAP, 0, Ui.dp(2), 0, 0));
            }
            row.setOnClickListener(v -> open(it.sbn, n.contentIntent, locked));
            card.addView(row);
        }
        if (!isExpanded && g.items.size() > shown) {
            TextView more = Ui.line(c, 13, p.accent, 500);
            more.setText("+" + (g.items.size() - shown) + " more");
            more.setPadding(Ui.dp(46), Ui.dp(4), 0, Ui.dp(8));
            more.setOnClickListener(v -> toggle.run());
            card.addView(more);
        }
        return card;
    }

    // ---- actions ---------------------------------------------------------------------------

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

    private void sendBroadcastStyle(PendingIntent pi, Intent fill) {
        send(pi, fill);
    }
}
