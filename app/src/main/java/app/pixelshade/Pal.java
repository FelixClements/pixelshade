package app.pixelshade;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Color;

/** Material You colours from the wallpaper palette, like the Pixel shade uses. */
final class Pal {
    final boolean dark;
    final int scrim;
    final int notifSheet;
    final int onNotifSheet;
    final int onNotifSheetVariant;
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
            // Material 3 Expressive 3-layer hierarchy: deep blurred QS scrim, calm accent-tinted
            // rounded notifications sheet, and darker notification cards nestled inside it.
            // Blending with neutral1 keeps ColorOS's VIBRANT palette restrained and avoids accent2's hue shift.
            scrim = Ui.alpha(Ui.blend(col(c, android.R.color.system_neutral1_1000),
                    col(c, android.R.color.system_neutral1_900), 0.45f), 0.80f);
            notifSheet = Ui.alpha(Ui.blend(col(c, android.R.color.system_neutral1_800),
                    col(c, android.R.color.system_accent1_800), 0.45f), 0.90f);
            onNotifSheet = col(c, android.R.color.system_neutral1_50);
            onNotifSheetVariant = col(c, android.R.color.system_neutral2_200);
            card = Ui.blend(col(c, android.R.color.system_neutral1_900),
                    col(c, android.R.color.system_accent1_900), 0.20f);
            onCard = col(c, android.R.color.system_neutral1_50);
            onCardVariant = col(c, android.R.color.system_neutral2_200);
            tileOff = col(c, android.R.color.system_neutral1_800);
            tileOffFg = col(c, android.R.color.system_neutral1_50);
            tileOffFg2 = col(c, android.R.color.system_neutral2_200);
            tileOn = col(c, android.R.color.system_accent1_100);
            tileOnFg = col(c, android.R.color.system_accent1_900);
            tileOnFg2 = col(c, android.R.color.system_accent1_700);
            accent = col(c, android.R.color.system_accent1_200);
            onAccent = col(c, android.R.color.system_accent1_800);
            sliderTrack = col(c, android.R.color.system_neutral1_800);
            sliderFill = col(c, android.R.color.system_accent1_200);
            sliderIcon = col(c, android.R.color.system_accent1_800);
            onScrim = col(c, android.R.color.system_neutral1_50);
            onScrimVariant = col(c, android.R.color.system_neutral2_200);
            ripple = 0x33FFFFFF;
            pill = col(c, android.R.color.system_neutral1_800);
            onPill = col(c, android.R.color.system_neutral1_50);
        } else {
            // Material 3 Expressive 3-layer hierarchy: darker frosted QS scrim, softly accent-tinted
            // rounded notifications sheet, and crisp neutral cards inside it (no accent2 purple shift).
            int primary = tame(col(c, android.R.color.system_accent1_600),
                    col(c, android.R.color.system_neutral1_600));
            int sheetAccent = Ui.blend(col(c, android.R.color.system_accent1_100),
                    col(c, android.R.color.system_accent1_200), 0.45f);
            scrim = Ui.alpha(Ui.blend(col(c, android.R.color.system_neutral1_200),
                    col(c, android.R.color.system_neutral1_300), 0.55f), 0.80f);
            notifSheet = Ui.alpha(Ui.blend(col(c, android.R.color.system_neutral1_100),
                    sheetAccent, 0.45f), 0.92f);
            onNotifSheet = col(c, android.R.color.system_neutral1_900);
            onNotifSheetVariant = col(c, android.R.color.system_neutral2_700);
            card = Ui.blend(col(c, android.R.color.system_neutral1_10),
                    col(c, android.R.color.system_neutral1_50), 0.30f);
            onCard = col(c, android.R.color.system_neutral1_900);
            onCardVariant = col(c, android.R.color.system_neutral2_700);
            tileOff = Ui.blend(col(c, android.R.color.system_neutral1_50),
                    col(c, android.R.color.system_neutral1_100), 0.45f);
            tileOffFg = col(c, android.R.color.system_neutral1_900);
            tileOffFg2 = col(c, android.R.color.system_neutral2_700);
            tileOn = primary;
            tileOnFg = col(c, android.R.color.system_accent1_0);
            tileOnFg2 = col(c, android.R.color.system_accent1_100);
            accent = primary;
            onAccent = col(c, android.R.color.system_accent1_0);
            sliderTrack = col(c, android.R.color.system_neutral1_100);
            sliderFill = primary;
            sliderIcon = col(c, android.R.color.system_accent1_0);
            onScrim = col(c, android.R.color.system_neutral1_900);
            onScrimVariant = col(c, android.R.color.system_neutral2_700);
            ripple = 0x22000000;
            pill = card;
            onPill = col(c, android.R.color.system_neutral1_900);
        }
    }

    /** Pulls hyper-saturated accents (like ColorOS VIBRANT presets) toward the same-tone neutral without altering calm TONAL_SPOT hues. */
    private static int tame(int accent, int sameToneNeutral) {
        float[] hsv = new float[3];
        Color.colorToHSV(accent, hsv);
        if (hsv[1] <= 0.62f) {
            return accent;
        }
        float t = ((hsv[1] - 0.62f) / 0.38f) * 0.48f;
        return Ui.blend(accent, sameToneNeutral, t);
    }

    private static int col(Context c, int id) {
        return c.getColor(id);
    }
}
