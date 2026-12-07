package app.pixelshade;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;

/**
 * Colours for one media player, taken from its album art like the Pixel player does (a Material You
 * "tonal spot" scheme seeded by the art). Tones are CIELAB L*, which is what Material's HCT tone is.
 */
final class MediaColors {
    /** Scrim over the art, left and right end (Pixel: secondary and primary tone 20). */
    final int bgStart;
    final int bgEnd;
    final int text;
    final int text2;
    /** Play button and output chip (primary tone 90) and their content (primary tone 10). */
    final int button;
    final int onButton;

    private MediaColors(int bgStart, int bgEnd, int text, int text2, int button, int onButton) {
        this.bgStart = bgStart;
        this.bgEnd = bgEnd;
        this.text = text;
        this.text2 = text2;
        this.button = button;
        this.onButton = onButton;
    }

    /** The wallpaper scheme, for players without art. */
    static MediaColors system(Context c) {
        return new MediaColors(
                c.getColor(android.R.color.system_accent2_800),
                c.getColor(android.R.color.system_accent1_800),
                c.getColor(android.R.color.system_neutral1_50),
                c.getColor(android.R.color.system_neutral2_200),
                c.getColor(android.R.color.system_accent1_100),
                c.getColor(android.R.color.system_accent1_900));
    }

    static MediaColors fromArt(Bitmap art) {
        double[] seed = seed(art);
        double hue = seed[0];
        double chroma = seed[1];
        // Tonal spot: a strong primary, a muted secondary and almost grey neutrals, all on the seed hue.
        // Grey art stays grey-ish instead of being painted with a random strong colour.
        double primary = chroma < 10 ? 4 + chroma * 1.5 : 40;
        double secondary = Math.min(primary, 14);
        return new MediaColors(
                lch(20, secondary, hue),
                lch(20, primary, hue),
                lch(95, 4, hue),
                lch(80, 8, hue),
                lch(90, Math.min(primary, 28), hue),
                lch(10, Math.min(primary, 30), hue));
    }

    /** Hue (degrees) and chroma of the most colourful common colour in the bitmap. */
    private static double[] seed(Bitmap art) {
        int[] px;
        try {
            Bitmap b = art;
            if (b.getConfig() == Bitmap.Config.HARDWARE) {
                b = b.copy(Bitmap.Config.ARGB_8888, false);
            }
            Bitmap s = Bitmap.createScaledBitmap(b, 32, 32, true);
            px = new int[32 * 32];
            s.getPixels(px, 0, 32, 0, 0, 32, 32);
        } catch (Throwable t) {
            return new double[]{250, 0};
        }
        final int buckets = 36;
        double[] score = new double[buckets];
        double[] sumA = new double[buckets];
        double[] sumB = new double[buckets];
        double[] sumC = new double[buckets];
        int[] count = new int[buckets];
        double allA = 0;
        double allB = 0;
        for (int p : px) {
            if (Color.alpha(p) < 128) {
                continue;
            }
            double[] lab = lab(p);
            allA += lab[1];
            allB += lab[2];
            double c = Math.hypot(lab[1], lab[2]);
            if (c < 8 || lab[0] < 12 || lab[0] > 96) {
                continue;
            }
            double h = (Math.toDegrees(Math.atan2(lab[2], lab[1])) + 360) % 360;
            int i = (int) (h / (360.0 / buckets)) % buckets;
            score[i] += c;
            sumA[i] += lab[1];
            sumB[i] += lab[2];
            sumC[i] += c;
            count[i]++;
        }
        // Neighbouring hues vote together so a colour split over two buckets still wins.
        int best = -1;
        double bestScore = 0;
        for (int i = 0; i < buckets; i++) {
            double s = score[i] + 0.5 * (score[(i + 1) % buckets] + score[(i + buckets - 1) % buckets]);
            if (s > bestScore) {
                bestScore = s;
                best = i;
            }
        }
        if (best < 0 || count[best] < px.length / 100) {
            double h = (Math.toDegrees(Math.atan2(allB, allA)) + 360) % 360;
            return new double[]{h, Math.min(6, Math.hypot(allA, allB) / px.length)};
        }
        double h = (Math.toDegrees(Math.atan2(sumB[best], sumA[best])) + 360) % 360;
        return new double[]{h, sumC[best] / count[best]};
    }

    /**
     * Cuts plain bars off the art (video thumbnails are often letterboxed), so the card does not show
     * a frame inside the art. At most a third of each side is removed.
     */
    static Bitmap trimBars(Bitmap art) {
        try {
            Bitmap b = art.getConfig() == Bitmap.Config.HARDWARE ? art.copy(Bitmap.Config.ARGB_8888, false) : art;
            int w = b.getWidth();
            int h = b.getHeight();
            int top = 0;
            while (top < h / 3 && uniform(b, 0, top, w, 1)) {
                top++;
            }
            int bottom = 0;
            while (bottom < h / 3 && uniform(b, 0, h - 1 - bottom, w, 1)) {
                bottom++;
            }
            int left = 0;
            while (left < w / 3 && uniform(b, left, top, 1, h - top - bottom)) {
                left++;
            }
            int right = 0;
            while (right < w / 3 && uniform(b, w - 1 - right, top, 1, h - top - bottom)) {
                right++;
            }
            // ignore a pixel or two of edge noise
            if (top + bottom + left + right <= 4) {
                return art;
            }
            return Bitmap.createBitmap(b, left, top, w - left - right, h - top - bottom);
        } catch (Throwable t) {
            return art;
        }
    }

    /** True when sampled pixels along a row or column are all (nearly) the same colour. */
    private static boolean uniform(Bitmap b, int x, int y, int w, int h) {
        int n = 24;
        int first = b.getPixel(x, y);
        for (int i = 1; i <= n; i++) {
            int px = w > 1 ? x + (int) ((long) (w - 1) * i / n) : x;
            int py = h > 1 ? y + (int) ((long) (h - 1) * i / n) : y;
            int p = b.getPixel(px, py);
            if (Math.abs(Color.red(p) - Color.red(first)) > 14 || Math.abs(Color.green(p) - Color.green(first)) > 14
                    || Math.abs(Color.blue(p) - Color.blue(first)) > 14) {
                return false;
            }
        }
        return true;
    }

    // ---- CIELAB ------------------------------------------------------------------------------

    private static final double XN = 0.95047;
    private static final double ZN = 1.08883;

    private static double lin(int c) {
        double v = c / 255.0;
        return v <= 0.04045 ? v / 12.92 : Math.pow((v + 0.055) / 1.055, 2.4);
    }

    private static double f(double t) {
        return t > 0.008856 ? Math.cbrt(t) : 7.787 * t + 16.0 / 116;
    }

    private static double finv(double f) {
        double f3 = f * f * f;
        return f3 > 0.008856 ? f3 : (f - 16.0 / 116) / 7.787;
    }

    static double[] lab(int argb) {
        double r = lin(Color.red(argb));
        double g = lin(Color.green(argb));
        double b = lin(Color.blue(argb));
        double x = (0.4124 * r + 0.3576 * g + 0.1805 * b) / XN;
        double y = 0.2126 * r + 0.7152 * g + 0.0722 * b;
        double z = (0.0193 * r + 0.1192 * g + 0.9505 * b) / ZN;
        double fx = f(x);
        double fy = f(y);
        double fz = f(z);
        return new double[]{116 * fy - 16, 500 * (fx - fy), 200 * (fy - fz)};
    }

    /** sRGB colour for tone L, chroma C, hue h; chroma is reduced until it fits in sRGB. */
    static int lch(double l, double c, double hDeg) {
        double h = Math.toRadians(hDeg);
        double lo = 0;
        double hi = c;
        int out = toRgb(l, 0, 0);
        if (fits(l, c * Math.cos(h), c * Math.sin(h))) {
            return toRgb(l, c * Math.cos(h), c * Math.sin(h));
        }
        for (int i = 0; i < 16; i++) {
            double m = (lo + hi) / 2;
            if (fits(l, m * Math.cos(h), m * Math.sin(h))) {
                lo = m;
                out = toRgb(l, m * Math.cos(h), m * Math.sin(h));
            } else {
                hi = m;
            }
        }
        return out;
    }

    private static double[] linRgb(double l, double a, double b) {
        double fy = (l + 16) / 116;
        double x = XN * finv(fy + a / 500);
        double y = finv(fy);
        double z = ZN * finv(fy - b / 200);
        return new double[]{
                3.2406 * x - 1.5372 * y - 0.4986 * z,
                -0.9689 * x + 1.8758 * y + 0.0415 * z,
                0.0557 * x - 0.2040 * y + 1.0570 * z};
    }

    private static boolean fits(double l, double a, double b) {
        for (double v : linRgb(l, a, b)) {
            if (v < -1e-4 || v > 1 + 1e-4) {
                return false;
            }
        }
        return true;
    }

    private static int toRgb(double l, double a, double b) {
        double[] rgb = linRgb(l, a, b);
        int[] o = new int[3];
        for (int i = 0; i < 3; i++) {
            double v = Math.max(0, Math.min(1, rgb[i]));
            v = v <= 0.0031308 ? 12.92 * v : 1.055 * Math.pow(v, 1 / 2.4) - 0.055;
            o[i] = (int) Math.round(v * 255);
        }
        return Color.rgb(o[0], o[1], o[2]);
    }
}
