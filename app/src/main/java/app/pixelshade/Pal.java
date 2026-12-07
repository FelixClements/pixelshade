package app.pixelshade;

import android.content.Context;
import android.content.res.Configuration;

/** Material You colours from the wallpaper palette, like the Pixel shade uses. */
final class Pal {
    final boolean dark;
    final int scrim;
    final int card;
    final int onCard;
    final int onCardVariant;
    final int tileOff;
    final int tileOffFg;
    final int tileOffFg2;
    final int tileOn;
    final int tileOnFg;
    final int tileOnFg2;
    final int accent;
    final int onAccent;
    final int sliderTrack;
    final int sliderFill;
    final int sliderIcon;
    final int onScrim;
    final int onScrimVariant;
    final int ripple;
    final int pill;
    final int onPill;

    Pal(Context c) {
        dark = (c.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        if (dark) {
            scrim = Ui.alpha(col(c, android.R.color.system_neutral1_900), 0.86f);
            card = col(c, android.R.color.system_neutral1_800);
            onCard = col(c, android.R.color.system_neutral1_50);
            onCardVariant = col(c, android.R.color.system_neutral2_200);
            tileOff = col(c, android.R.color.system_neutral2_800);
            tileOffFg = col(c, android.R.color.system_neutral1_50);
            tileOffFg2 = col(c, android.R.color.system_neutral2_200);
            tileOn = col(c, android.R.color.system_accent1_100);
            tileOnFg = col(c, android.R.color.system_accent1_900);
            tileOnFg2 = col(c, android.R.color.system_accent1_700);
            accent = col(c, android.R.color.system_accent1_200);
            onAccent = col(c, android.R.color.system_accent1_800);
            sliderTrack = col(c, android.R.color.system_neutral2_800);
            sliderFill = col(c, android.R.color.system_accent1_200);
            sliderIcon = col(c, android.R.color.system_accent1_800);
            onScrim = col(c, android.R.color.system_neutral1_50);
            onScrimVariant = col(c, android.R.color.system_neutral2_200);
            ripple = 0x33FFFFFF;
            pill = col(c, android.R.color.system_neutral2_800);
            onPill = col(c, android.R.color.system_neutral1_50);
        } else {
            scrim = Ui.alpha(col(c, android.R.color.system_neutral1_50), 0.90f);
            card = col(c, android.R.color.system_neutral1_10);
            onCard = col(c, android.R.color.system_neutral1_900);
            onCardVariant = col(c, android.R.color.system_neutral2_700);
            tileOff = col(c, android.R.color.system_neutral2_100);
            tileOffFg = col(c, android.R.color.system_neutral1_900);
            tileOffFg2 = col(c, android.R.color.system_neutral2_700);
            tileOn = col(c, android.R.color.system_accent1_600);
            tileOnFg = col(c, android.R.color.system_accent1_0);
            tileOnFg2 = col(c, android.R.color.system_accent1_100);
            accent = col(c, android.R.color.system_accent1_600);
            onAccent = col(c, android.R.color.system_accent1_0);
            sliderTrack = col(c, android.R.color.system_accent2_100);
            sliderFill = col(c, android.R.color.system_accent1_600);
            sliderIcon = col(c, android.R.color.system_accent1_0);
            onScrim = col(c, android.R.color.system_neutral1_900);
            onScrimVariant = col(c, android.R.color.system_neutral2_700);
            ripple = 0x22000000;
            pill = col(c, android.R.color.system_neutral1_10);
            onPill = col(c, android.R.color.system_neutral1_900);
        }
    }

    private static int col(Context c, int id) {
        return c.getColor(id);
    }
}
