package com.yearring.music;

import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;

/** Shared visual tokens and window treatment for the library and player. */
public final class MusicTheme {
    public enum Mode { DARK, LIGHT, SYSTEM }
    private static final String PREFERENCES = "gerbee_appearance";
    private static final String KEY_MODE = "theme_mode";
    public static final int BG = Color.rgb(16, 20, 23);
    public static final int SURFACE = Color.rgb(27, 34, 38);
    public static final int SURFACE_HIGH = Color.rgb(36, 48, 53);
    public static final int TEXT = Color.rgb(243, 245, 244);
    public static final int MUTED = Color.rgb(137, 150, 146);
    public static final int ACCENT = Color.rgb(181, 231, 192);
    public static final int ON_ACCENT = Color.rgb(17, 35, 24);
    public static final int STROKE = Color.rgb(47, 60, 63);

    /** Resolved once per surface so changing a preference cannot recolor old views halfway. */
    public static final class Palette {
        public final boolean dark;
        public final int BG, SURFACE, SURFACE_HIGH, TEXT, MUTED, ACCENT, ON_ACCENT, STROKE;

        private Palette(boolean dark, int bg, int surface, int surfaceHigh, int text, int muted,
                        int accent, int onAccent, int stroke) {
            this.dark = dark;
            BG = bg;
            SURFACE = surface;
            SURFACE_HIGH = surfaceHigh;
            TEXT = text;
            MUTED = muted;
            ACCENT = accent;
            ON_ACCENT = onAccent;
            STROKE = stroke;
        }
    }

    private static final Palette DARK = new Palette(true, BG, SURFACE, SURFACE_HIGH, TEXT,
            MUTED, ACCENT, ON_ACCENT, STROKE);
    private static final Palette LIGHT = new Palette(false, 0xFFF4F7F3, 0xFFFFFFFF, 0xFFE4ECE6,
            0xFF17251D, 0xFF54685A, 0xFF257043, 0xFFFFFFFF, 0xFFCCD9CF);

    private MusicTheme() { }

    public static Mode preference(Context context) {
        String value = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
                .getString(KEY_MODE, Mode.DARK.name());
        try { return Mode.valueOf(value); }
        catch (IllegalArgumentException | NullPointerException ignored) { return Mode.DARK; }
    }

    public static void setPreference(Context context, Mode mode) {
        if (mode == null) throw new IllegalArgumentException("Theme mode is required");
        context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).edit()
                .putString(KEY_MODE, mode.name()).apply();
    }

    public static String preferenceLabel(Context context) {
        return switch (preference(context)) {
            case DARK -> "深色";
            case LIGHT -> "浅色";
            case SYSTEM -> "跟随系统";
        };
    }

    public static Palette palette(Context context) {
        Mode mode = preference(context);
        boolean night = (context.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        return mode == Mode.DARK || (mode == Mode.SYSTEM && night) ? DARK : LIGHT;
    }

    public static int themeResId(Context context) {
        return palette(context).dark ? R.style.Theme_YearRingMusic : R.style.Theme_YearRingMusic_Light;
    }

    public static int dp(Context context, float value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    public static GradientDrawable surface(Context context, int color, int radius) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(dp(context, radius));
        return drawable;
    }

    public static RippleDrawable ripple(Context context, int color, int radius) {
        GradientDrawable shape = surface(context, color, radius);
        int ripple = palette(context).dark ? Color.argb(35, 200, 241, 211) : Color.argb(28, 20, 70, 38);
        return new RippleDrawable(ColorStateList.valueOf(ripple),
                shape, surface(context, Color.WHITE, radius));
    }

    /** Insets are applied to the outer host, leaving the child layout's spacing intact. */
    public static void applyWindow(Window window, View host) {
        Palette colors = palette(host.getContext());
        window.setStatusBarColor(colors.BG);
        window.setNavigationBarColor(colors.BG);
        int flags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION;
        if (!colors.dark) flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        window.getDecorView().setSystemUiVisibility(flags);
        if (Build.VERSION.SDK_INT >= 29) window.setNavigationBarContrastEnforced(false);
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false);
            WindowInsetsController controller = window.getInsetsController();
            int lightBars = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                    | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
            if (controller != null) controller.setSystemBarsAppearance(colors.dark ? 0 : lightBars, lightBars);
        }
        host.setOnApplyWindowInsetsListener((view, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                Insets keyboard = insets.getInsets(WindowInsets.Type.ime());
                view.setPadding(bars.left, bars.top, bars.right, Math.max(bars.bottom, keyboard.bottom));
            } else {
                view.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                        insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            }
            return insets;
        });
        host.requestApplyInsets();
    }
}
