package app.pixelshade;

import android.app.Activity;
import android.content.res.ColorStateList;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Pick which Quick Settings tiles are shown and in what order. Saved right away; the shade uses it next time it opens. */
public class EditTilesActivity extends Activity {
    private Pal pal;
    private LinearLayout list;
    private List<String> shown;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        Ui.init(this);
        pal = new Pal(this);
        shown = Tiles.shown(this);

        LinearLayout root = Ui.column(this);
        root.setPadding(Ui.dp(16), Ui.dp(56), Ui.dp(16), Ui.dp(24));

        LinearLayout top = Ui.row(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = Ui.text(this, 28, pal.onCard, 400);
        title.setText("Edit tiles");
        top.addView(title, Ui.lp(0, Ui.WRAP, 1));
        TextView reset = Ui.text(this, 14, pal.onPill, 500);
        reset.setText("Reset");
        reset.setPadding(Ui.dp(18), Ui.dp(10), Ui.dp(18), Ui.dp(10));
        reset.setBackground(Ui.ripple(pal.pill, 20, pal.ripple));
        reset.setOnClickListener(v -> {
            shown = new ArrayList<>(Arrays.asList(Tiles.ALL));
            shown.removeIf(id -> !Tiles.available(this, id));
            save();
        });
        top.addView(reset);
        root.addView(top, Ui.lp(Ui.MATCH, Ui.WRAP, Ui.dp(8), 0, 0, Ui.dp(8)));

        TextView hint = Ui.text(this, 14, pal.onCardVariant, 400);
        hint.setText("Use the arrows to change the order, − to hide a tile and + to add it back. "
                + "The first 4 tiles show when the shade is pulled down once.");
        root.addView(hint, Ui.lp(Ui.MATCH, Ui.WRAP, Ui.dp(8), 0, Ui.dp(8), Ui.dp(16)));

        list = Ui.column(this);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(list);
        root.addView(scroll, Ui.lp(Ui.MATCH, 0, 1));
        setContentView(root);
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            int nav = insets.getInsets(android.view.WindowInsets.Type.navigationBars()).bottom;
            v.setPadding(v.getPaddingLeft(), v.getPaddingTop(), v.getPaddingRight(), Ui.dp(8) + nav);
            return insets;
        });
        if (!pal.dark) {
            getWindow().getInsetsController().setSystemBarsAppearance(
                    android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                            | android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS,
                    android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                            | android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS);
        }
        rebuild();
    }

    private void save() {
        Tiles.saveShown(this, shown);
        rebuild();
    }

    private void rebuild() {
        list.removeAllViews();
        list.addView(section("Shown"));
        for (int i = 0; i < shown.size(); i++) {
            list.addView(row(shown.get(i), true, i));
        }
        List<String> hidden = new ArrayList<>();
        for (String id : Tiles.ALL) {
            if (!shown.contains(id) && Tiles.available(this, id)) {
                hidden.add(id);
            }
        }
        if (!hidden.isEmpty()) {
            list.addView(section("Hidden"));
            for (String id : hidden) {
                list.addView(row(id, false, -1));
            }
        }
    }

    private View section(String name) {
        TextView t = Ui.text(this, 14, pal.accent, 500);
        t.setText(name);
        t.setPadding(Ui.dp(8), Ui.dp(16), 0, Ui.dp(8));
        return t;
    }

    private View row(String id, boolean on, int index) {
        Tiles.Tile t = Tiles.make(id);
        LinearLayout r = Ui.row(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(Ui.dp(16), 0, Ui.dp(8), 0);
        r.setBackground(Ui.rect(on ? pal.tileOn : pal.tileOff, 20));
        int fg = on ? pal.tileOnFg : pal.tileOffFg;

        ImageView icon = Ui.icon(this, t.icon, fg);
        r.addView(icon, Ui.lp(Ui.dp(22), Ui.dp(22)));
        TextView label = Ui.line(this, 15, fg, 500);
        label.setText(t.label);
        LinearLayout.LayoutParams labelLp = Ui.lp(0, Ui.WRAP, 1);
        labelLp.leftMargin = Ui.dp(14);
        r.addView(label, labelLp);

        if (on) {
            ImageView up = arrow(R.drawable.ic_up, fg, index > 0, () -> move(index, -1));
            up.setContentDescription("Move " + t.label + " up");
            r.addView(up, Ui.lp(Ui.dp(40), Ui.dp(40)));
            ImageView down = arrow(R.drawable.ic_down, fg, index < shown.size() - 1, () -> move(index, 1));
            down.setContentDescription("Move " + t.label + " down");
            r.addView(down, Ui.lp(Ui.dp(40), Ui.dp(40)));
        }
        ImageView toggle = arrow(on ? R.drawable.ic_remove : R.drawable.ic_add, fg, true, () -> {
            if (on) {
                shown.remove(id);
            } else {
                shown.add(id);
            }
            save();
        });
        toggle.setContentDescription((on ? "Hide " : "Add ") + t.label);
        r.addView(toggle, Ui.lp(Ui.dp(44), Ui.dp(44)));

        LinearLayout.LayoutParams lp = Ui.lp(Ui.MATCH, Ui.dp(64), 0, 0, 0, Ui.dp(8));
        r.setLayoutParams(lp);
        return r;
    }

    private ImageView arrow(int res, int fg, boolean enabled, Runnable click) {
        ImageView b = Ui.icon(this, res, fg);
        b.setPadding(Ui.dp(8), Ui.dp(8), Ui.dp(8), Ui.dp(8));
        b.setImageTintList(ColorStateList.valueOf(Ui.alpha(fg, enabled ? 1f : 0.3f)));
        b.setEnabled(enabled);
        b.setBackground(Ui.ripple(0, 20, Ui.alpha(fg, 0.18f)));
        b.setOnClickListener(v -> click.run());
        return b;
    }

    private void move(int index, int by) {
        int to = index + by;
        if (to < 0 || to >= shown.size()) {
            return;
        }
        String id = shown.remove(index);
        shown.add(to, id);
        save();
    }
}
