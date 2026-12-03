package io.github.keymusic;

/**
 * Упрощённая тональная палитра Material You (M3).
 * Seed-цвет переводится в CIE LCh; оттенок и насыщенность фиксируются, а светлота L*
 * задаёт «тон» (T0…T100), как в HCT. Цвет вне sRGB ужимается по насыщенности.
 * Считается один раз при смене настроек — никакой нагрузки во время работы.
 */
final class ThemeColors {

    static final int[] SEEDS = {
            0xFF0B57D0, 0xFF6750A4, 0xFF006A6A, 0xFF386A20,
            0xFF7D5700, 0xFFB3541E, 0xFFB3261E, 0xFF9C4146,
    };
    static final String[] SEED_NAMES = {
            "Синий", "Сирень", "Бирюза", "Зелёный",
            "Янтарь", "Оранжевый", "Красный", "Роза",
    };

    /**
     * Цвет по умолчанию, общий для всех приложений Key*: Settings.Global {@code keyapps_accent}
     * (индекс в SEEDS, выставляет debloat/ct07-debloat.sh --color). Действует, пока цвет не выбран в самом приложении.
     */
    static int defaultSeed(android.content.Context c, int fallback) {
        int s = android.provider.Settings.Global.getInt(c.getContentResolver(), "keyapps_accent", fallback);
        return s < 0 || s >= SEEDS.length ? fallback : s;
    }

    boolean dark;
    int primary, onPrimary, primaryContainer, onPrimaryContainer;
    int secondaryContainer, onSecondaryContainer;
    int surface, surfaceContainer, surfaceContainerHigh, surfaceContainerHighest;
    int onSurface, onSurfaceVariant, outline, outlineVariant, error, scrim;

    static ThemeColors from(int seed, boolean dark) {
        double[] lch = toLch(seed);
        double h = lch[2];
        double c = Math.max(lch[1], 40);
        ThemeColors t = new ThemeColors();
        t.dark = dark;
        if (!dark) {
            t.primary = tone(h, c, 40);
            t.onPrimary = tone(h, c, 100);
            t.primaryContainer = tone(h, c, 90);
            t.onPrimaryContainer = tone(h, c, 10);
            t.secondaryContainer = tone(h, 16, 90);
            t.onSecondaryContainer = tone(h, 16, 10);
            t.surface = tone(h, 4, 98);
            t.surfaceContainer = tone(h, 4, 94);
            t.surfaceContainerHigh = tone(h, 4, 92);
            t.surfaceContainerHighest = tone(h, 4, 90);
            t.onSurface = tone(h, 4, 10);
            t.onSurfaceVariant = tone(h, 8, 30);
            t.outline = tone(h, 8, 50);
            t.outlineVariant = tone(h, 8, 80);
            t.error = 0xFFB3261E;
        } else {
            t.primary = tone(h, c, 80);
            t.onPrimary = tone(h, c, 20);
            t.primaryContainer = tone(h, c, 30);
            t.onPrimaryContainer = tone(h, c, 90);
            t.secondaryContainer = tone(h, 16, 30);
            t.onSecondaryContainer = tone(h, 16, 90);
            t.surface = tone(h, 4, 6);
            t.surfaceContainer = tone(h, 4, 12);
            t.surfaceContainerHigh = tone(h, 4, 17);
            t.surfaceContainerHighest = tone(h, 4, 22);
            t.onSurface = tone(h, 4, 90);
            t.onSurfaceVariant = tone(h, 8, 80);
            t.outline = tone(h, 8, 60);
            t.outlineVariant = tone(h, 8, 30);
            t.error = 0xFFF2B8B5;
        }
        t.scrim = 0x99000000;
        return t;
    }

    static int withAlpha(int color, int alpha) {
        return (color & 0x00FFFFFF) | (alpha << 24);
    }

    // ---- CIE Lab / LCh <-> sRGB ----

    private static final double XN = 0.95047, YN = 1.0, ZN = 1.08883;
    private static final double EPS = 216.0 / 24389.0, KAPPA = 24389.0 / 27.0;

    private static double lin(int v) {
        double c = v / 255.0;
        return c <= 0.04045 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4);
    }

    private static int gam(double l) {
        double c = l <= 0.0031308 ? 12.92 * l : 1.055 * Math.pow(l, 1 / 2.4) - 0.055;
        return (int) Math.round(Math.max(0, Math.min(1, c)) * 255);
    }

    private static double f(double t) {
        return t > EPS ? Math.cbrt(t) : (KAPPA * t + 16) / 116;
    }

    private static double finv(double t) {
        double t3 = t * t * t;
        return t3 > EPS ? t3 : (116 * t - 16) / KAPPA;
    }

    static double[] toLch(int argb) {
        double r = lin((argb >> 16) & 0xFF), g = lin((argb >> 8) & 0xFF), b = lin(argb & 0xFF);
        double x = 0.4124 * r + 0.3576 * g + 0.1805 * b;
        double y = 0.2126 * r + 0.7152 * g + 0.0722 * b;
        double z = 0.0193 * r + 0.1192 * g + 0.9505 * b;
        double fx = f(x / XN), fy = f(y / YN), fz = f(z / ZN);
        double l = 116 * fy - 16, a = 500 * (fx - fy), bb = 200 * (fy - fz);
        double hue = Math.toDegrees(Math.atan2(bb, a));
        if (hue < 0) hue += 360;
        return new double[]{l, Math.hypot(a, bb), hue};
    }

    /** Линейный RGB для (L, C, h); null — вне охвата sRGB. */
    private static double[] rgb(double l, double c, double h) {
        double hr = Math.toRadians(h);
        double a = c * Math.cos(hr), b = c * Math.sin(hr);
        double fy = (l + 16) / 116, fx = fy + a / 500, fz = fy - b / 200;
        double x = XN * finv(fx), y = YN * finv(fy), z = ZN * finv(fz);
        double r = 3.2406 * x - 1.5372 * y - 0.4986 * z;
        double g = -0.9689 * x + 1.8758 * y + 0.0415 * z;
        double bl = 0.0557 * x - 0.2040 * y + 1.0570 * z;
        final double e = 1e-4;
        if (r < -e || r > 1 + e || g < -e || g > 1 + e || bl < -e || bl > 1 + e) return null;
        return new double[]{r, g, bl};
    }

    static int tone(double h, double c, double l) {
        if (l >= 100) return 0xFFFFFFFF;
        if (l <= 0) return 0xFF000000;
        double[] v = rgb(l, c, h);
        if (v == null) {
            double lo = 0, hi = c;
            v = rgb(l, 0, h);
            for (int i = 0; i < 18; i++) {
                double mid = (lo + hi) / 2;
                double[] m = rgb(l, mid, h);
                if (m != null) { v = m; lo = mid; } else { hi = mid; }
            }
        }
        return 0xFF000000 | (gam(v[0]) << 16) | (gam(v[1]) << 8) | gam(v[2]);
    }
}
