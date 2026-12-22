package com.yearring.music;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Insets;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.media.ExifInterface;
import android.os.Build;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;

/** Shared visual tokens, custom wallpaper storage, and window treatment for the library and player. */
public final class MusicTheme {
    public enum Mode { DARK, LIGHT, SYSTEM, CUSTOM }
    public enum CustomStyle { AUTO, DARK_GLASS, LIGHT_GLASS }

    private static final String PREFERENCES = "gerbee_appearance";
    private static final String KEY_MODE = "theme_mode";
    private static final String KEY_CUSTOM_STYLE = "custom_style";
    private static final String KEY_SCRIM_PERCENT = "custom_scrim_percent";
    private static final String KEY_IMAGE_DARK_HINT = "custom_image_dark_hint";

    private static final int DEFAULT_SCRIM_PERCENT = 45;
    private static final int MIN_SCRIM_PERCENT = 10;
    private static final int MAX_SCRIM_PERCENT = 85;
    private static final int MAX_WALLPAPER_BYTES = 25 * 1024 * 1024;
    private static final int MAX_WALLPAPER_DIMENSION = 16_384;
    private static final int MAX_DECODED_EDGE = 1600;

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
        public final boolean customWallpaper;
        public final int BG, SURFACE, SURFACE_HIGH, TEXT, MUTED, ACCENT, ON_ACCENT, STROKE;

        private Palette(
                boolean dark,
                boolean customWallpaper,
                int bg,
                int surface,
                int surfaceHigh,
                int text,
                int muted,
                int accent,
                int onAccent,
                int stroke
        ) {
            this.dark = dark;
            this.customWallpaper = customWallpaper;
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

    private static final Palette DARK = new Palette(
            true, false, BG, SURFACE, SURFACE_HIGH, TEXT, MUTED, ACCENT, ON_ACCENT, STROKE);
    private static final Palette LIGHT = new Palette(
            false, false, 0xFFF4F7F3, 0xFFFFFFFF, 0xFFE4ECE6,
            0xFF17251D, 0xFF54685A, 0xFF257043, 0xFFFFFFFF, 0xFFCCD9CF);
    private static final Palette CUSTOM_DARK_GLASS = new Palette(
            true, true, BG,
            Color.argb(172, 22, 29, 33),
            Color.argb(204, 33, 44, 49),
            Color.rgb(246, 248, 247),
            Color.rgb(196, 208, 204),
            ACCENT,
            ON_ACCENT,
            Color.argb(115, 255, 255, 255));
    private static final Palette CUSTOM_LIGHT_GLASS = new Palette(
            false, true, 0xFFF4F7F3,
            Color.argb(188, 255, 255, 255),
            Color.argb(214, 230, 239, 233),
            0xFF122119,
            0xFF394E41,
            0xFF1F6B3F,
            0xFFFFFFFF,
            Color.argb(130, 25, 50, 35));

    private static final Object CACHE_LOCK = new Object();
    private static String cachedPath = "";
    private static long cachedModified = -1L;
    private static long cachedLength = -1L;
    private static Bitmap cachedBitmap;

    private MusicTheme() { }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE);
    }

    public static Mode preference(Context context) {
        String value = prefs(context).getString(KEY_MODE, Mode.DARK.name());
        try {
            return Mode.valueOf(value);
        } catch (IllegalArgumentException | NullPointerException ignored) {
            return Mode.DARK;
        }
    }

    public static void setPreference(Context context, Mode mode) {
        if (mode == null) throw new IllegalArgumentException("Theme mode is required");
        prefs(context).edit().putString(KEY_MODE, mode.name()).apply();
    }

    public static String preferenceLabel(Context context) {
        return switch (preference(context)) {
            case DARK -> "深色";
            case LIGHT -> "浅色";
            case SYSTEM -> "跟随系统";
            case CUSTOM -> hasCustomWallpaper(context) ? "自定义图片" : "自定义图片（未设置）";
        };
    }

    public static CustomStyle customStyle(Context context) {
        String value = prefs(context).getString(KEY_CUSTOM_STYLE, CustomStyle.AUTO.name());
        try {
            return CustomStyle.valueOf(value);
        } catch (IllegalArgumentException | NullPointerException ignored) {
            return CustomStyle.AUTO;
        }
    }

    public static void setCustomStyle(Context context, CustomStyle style) {
        if (style == null) throw new IllegalArgumentException("CustomStyle is required");
        prefs(context).edit().putString(KEY_CUSTOM_STYLE, style.name()).apply();
    }

    public static String customStyleLabel(Context context) {
        return switch (customStyle(context)) {
            case AUTO -> "自动适配";
            case DARK_GLASS -> "深色玻璃";
            case LIGHT_GLASS -> "浅色玻璃";
        };
    }

    public static int scrimPercent(Context context) {
        int raw = prefs(context).getInt(KEY_SCRIM_PERCENT, DEFAULT_SCRIM_PERCENT);
        return clampScrim(raw);
    }

    public static void setScrimPercent(Context context, int percent) {
        prefs(context).edit().putInt(KEY_SCRIM_PERCENT, clampScrim(percent)).apply();
    }

    private static int clampScrim(int percent) {
        return Math.max(MIN_SCRIM_PERCENT, Math.min(MAX_SCRIM_PERCENT, percent));
    }

    public static int minScrimPercent() {
        return MIN_SCRIM_PERCENT;
    }

    public static int maxScrimPercent() {
        return MAX_SCRIM_PERCENT;
    }

    public static boolean hasCustomWallpaper(Context context) {
        File file = wallpaperFile(context);
        return file.isFile() && file.length() > 0L;
    }

    public static boolean isCustomWallpaperActive(Context context) {
        return preference(context) == Mode.CUSTOM && hasCustomWallpaper(context);
    }

    public static Palette palette(Context context) {
        Mode mode = preference(context);
        if (mode == Mode.CUSTOM && hasCustomWallpaper(context)) {
            CustomStyle style = customStyle(context);
            boolean darkHint = prefs(context).getBoolean(KEY_IMAGE_DARK_HINT, true);
            boolean useDarkGlass = style == CustomStyle.DARK_GLASS
                    || (style == CustomStyle.AUTO && darkHint);
            return useDarkGlass ? CUSTOM_DARK_GLASS : CUSTOM_LIGHT_GLASS;
        }
        boolean night = (context.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        return mode == Mode.DARK || mode == Mode.CUSTOM || (mode == Mode.SYSTEM && night)
                ? DARK : LIGHT;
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

    /**
     * Applies either the user's custom center-cropped wallpaper with readable scrim or the solid
     * theme background color to a root surface.
     */
    public static void applyRootBackground(View view) {
        Context context = view.getContext();
        Palette colors = palette(context);
        if (colors.customWallpaper) {
            Bitmap bitmap = loadWallpaperBitmap(context);
            if (bitmap != null) {
                view.setBackground(new WallpaperDrawable(bitmap, colors.dark, scrimPercent(context)));
                return;
            }
        }
        view.setBackgroundColor(colors.BG);
    }

    public static Bitmap loadWallpaperBitmap(Context context) {
        File file = wallpaperFile(context);
        if (!file.isFile() || file.length() <= 0L) return null;
        String path = file.getAbsolutePath();
        long modified = file.lastModified();
        long length = file.length();
        synchronized (CACHE_LOCK) {
            if (cachedBitmap != null && !cachedBitmap.isRecycled()
                    && path.equals(cachedPath)
                    && modified == cachedModified
                    && length == cachedLength) {
                return cachedBitmap;
            }
            Bitmap decoded = BitmapFactory.decodeFile(path);
            if (decoded != null) {
                cachedPath = path;
                cachedModified = modified;
                cachedLength = length;
                cachedBitmap = decoded;
            }
            return decoded;
        }
    }

    /**
     * Decodes, EXIF-rotates, downscales, analyzes luminance, and persists a user-selected image as
     * the custom wallpaper, switching the active preference to {@link Mode#CUSTOM}.
     */
    public static void saveCustomWallpaper(Context context, InputStream stream) throws IOException {
        if (stream == null) throw new IOException("无法打开所选图片");
        byte[] rawBytes = readBounded(stream, MAX_WALLPAPER_BYTES);
        if (rawBytes == null) {
            throw new IOException("图片文件过大（上限 25 MB），请选择较小的图片");
        }
        if (rawBytes.length == 0) {
            throw new IOException("所选图片内容为空");
        }
        if (!hasRecognizedImageHeader(rawBytes)) {
            throw new IOException("无法识别所选图片格式，请选择 JPG、PNG 或 WebP 图片");
        }

        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.length, bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw new IOException("无法识别所选图片格式，请选择 JPG、PNG 或 WebP 图片");
        }
        if (bounds.outWidth > MAX_WALLPAPER_DIMENSION || bounds.outHeight > MAX_WALLPAPER_DIMENSION) {
            throw new IOException("图片分辨率超出安全上限");
        }

        BitmapFactory.Options decodeOpts = new BitmapFactory.Options();
        decodeOpts.inSampleSize = computeSampleSize(bounds.outWidth, bounds.outHeight, MAX_DECODED_EDGE);
        decodeOpts.inPreferredConfig = Bitmap.Config.ARGB_8888;
        Bitmap decoded = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.length, decodeOpts);
        if (decoded == null) {
            throw new IOException("图片解码失败，请更换其他图片重试");
        }

        int exifOrientation = readExifOrientation(rawBytes);
        Bitmap normalized = normalizeBitmap(decoded, exifOrientation, MAX_DECODED_EDGE);
        if (normalized != decoded) {
            decoded.recycle();
        }
        persistWallpaperBitmap(context, normalized);
    }

    public static void saveCustomWallpaperBitmap(Context context, Bitmap source) throws IOException {
        if (source == null || source.isRecycled() || source.getWidth() <= 0 || source.getHeight() <= 0) {
            throw new IOException("无效的图片数据");
        }
        Bitmap copy = normalizeBitmap(
                source.copy(Bitmap.Config.ARGB_8888, false),
                ExifInterface.ORIENTATION_NORMAL,
                MAX_DECODED_EDGE
        );
        persistWallpaperBitmap(context, copy);
    }

    private static void persistWallpaperBitmap(Context context, Bitmap bitmap) throws IOException {
        float luminance = computeAverageLuminance(bitmap);
        boolean darkGlassPreferred = luminance < 0.62f;

        File target = wallpaperFile(context);
        File parent = target.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
            throw new IOException("无法创建主题外观存储目录");
        }
        File temp = new File(parent, "custom_wallpaper.jpg.tmp");
        try (FileOutputStream out = new FileOutputStream(temp)) {
            if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 88, out)) {
                throw new IOException("无法保存自定义背景图片");
            }
            out.flush();
        } catch (IOException error) {
            temp.delete();
            throw error;
        }
        if (target.exists() && !target.delete()) {
            temp.delete();
            throw new IOException("无法替换旧的自定义背景图片");
        }
        if (!temp.renameTo(target)) {
            temp.delete();
            throw new IOException("无法写入自定义背景图片");
        }

        synchronized (CACHE_LOCK) {
            cachedPath = target.getAbsolutePath();
            cachedModified = target.lastModified();
            cachedLength = target.length();
            cachedBitmap = bitmap;
        }
        prefs(context).edit()
                .putBoolean(KEY_IMAGE_DARK_HINT, darkGlassPreferred)
                .putString(KEY_MODE, Mode.CUSTOM.name())
                .apply();
    }

    public static void clearCustomWallpaper(Context context) {
        File file = wallpaperFile(context);
        if (file.exists()) {
            file.delete();
        }
        synchronized (CACHE_LOCK) {
            cachedPath = "";
            cachedModified = -1L;
            cachedLength = -1L;
            cachedBitmap = null;
        }
        SharedPreferences.Editor editor = prefs(context).edit();
        if (preference(context) == Mode.CUSTOM) {
            editor.putString(KEY_MODE, Mode.DARK.name());
        }
        editor.apply();
    }

    static File wallpaperFile(Context context) {
        return new File(new File(context.getFilesDir(), "appearance"), "custom_wallpaper.jpg");
    }

    private static byte[] readBounded(InputStream input, int maxBytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[16 * 1024];
        int read;
        while ((read = input.read(buffer)) != -1) {
            if (out.size() + read > maxBytes) {
                return null;
            }
            out.write(buffer, 0, read);
        }
        return out.toByteArray();
    }

    private static boolean hasRecognizedImageHeader(byte[] b) {
        if (b == null || b.length < 12) return false;
        // JPEG: FF D8 FF
        if ((b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8 && (b[2] & 0xFF) == 0xFF) return true;
        // PNG: 89 50 4E 47 0D 0A 1A 0A
        if ((b[0] & 0xFF) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G') return true;
        // WebP: RIFF....WEBP
        if (b[0] == 'R' && b[1] == 'I' && b[2] == 'F' && b[3] == 'F'
                && b[8] == 'W' && b[9] == 'E' && b[10] == 'B' && b[11] == 'P') return true;
        // GIF: GIF87a / GIF89a
        if (b[0] == 'G' && b[1] == 'I' && b[2] == 'F' && b[3] == '8') return true;
        // BMP: BM
        if (b[0] == 'B' && b[1] == 'M') return true;
        // HEIC / HEIF / AVIF ISO BMFF: ....ftyp
        return b[4] == 'f' && b[5] == 't' && b[6] == 'y' && b[7] == 'p';
    }

    private static int computeSampleSize(int width, int height, int maxEdge) {
        int sample = 1;
        while ((width / sample) > maxEdge * 2 || (height / sample) > maxEdge * 2) {
            sample *= 2;
        }
        return sample;
    }

    private static int readExifOrientation(byte[] rawBytes) {
        try {
            ExifInterface exif = new ExifInterface(new ByteArrayInputStream(rawBytes));
            return exif.getAttributeInt(
                    ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
        } catch (Throwable ignored) {
            return ExifInterface.ORIENTATION_NORMAL;
        }
    }

    private static Bitmap normalizeBitmap(Bitmap input, int orientation, int maxEdge) {
        int width = input.getWidth();
        int height = input.getHeight();
        Matrix matrix = new Matrix();
        switch (orientation) {
            case ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f);
            case ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f);
            case ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f);
            case ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.preScale(-1f, 1f);
            case ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.preScale(1f, -1f);
            case ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.postRotate(90f);
                matrix.preScale(-1f, 1f);
            }
            case ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.postRotate(270f);
                matrix.preScale(-1f, 1f);
            }
            default -> {
            }
        }
        int longest = Math.max(width, height);
        if (longest > maxEdge) {
            float scale = maxEdge / (float) longest;
            matrix.postScale(scale, scale);
        }
        if (matrix.isIdentity()) {
            return input;
        }
        Bitmap transformed = Bitmap.createBitmap(input, 0, 0, width, height, matrix, true);
        return transformed != null ? transformed : input;
    }

    static float computeAverageLuminance(Bitmap bitmap) {
        int width = bitmap.getWidth();
        int height = bitmap.getHeight();
        if (width <= 0 || height <= 0) return 0f;
        int stepX = Math.max(1, width / 24);
        int stepY = Math.max(1, height / 24);
        double sum = 0.0;
        int count = 0;
        for (int y = 0; y < height; y += stepY) {
            for (int x = 0; x < width; x += stepX) {
                int pixel = bitmap.getPixel(x, y);
                float r = Color.red(pixel) / 255f;
                float g = Color.green(pixel) / 255f;
                float b = Color.blue(pixel) / 255f;
                sum += 0.2126 * r + 0.7152 * g + 0.0722 * b;
                count++;
            }
        }
        return count == 0 ? 0f : (float) (sum / count);
    }

    /** Insets are applied to the outer host, leaving the child layout's spacing intact. */
    public static void applyWindow(Window window, View host) {
        Palette colors = palette(host.getContext());
        int barColor = colors.customWallpaper ? Color.TRANSPARENT : colors.BG;
        window.setStatusBarColor(barColor);
        window.setNavigationBarColor(barColor);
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

    /**
     * Center-cropped wallpaper drawable with a configurable scrim overlay so typography and lyrics
     * stay readable over any user-uploaded background image.
     */
    public static final class WallpaperDrawable extends Drawable {
        private final Bitmap bitmap;
        private final Paint bitmapPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final Paint basePaint = new Paint();
        private final Paint scrimPaint = new Paint();
        private final Matrix cropMatrix = new Matrix();
        private boolean darkGlass;
        private int scrimPercent;

        WallpaperDrawable(Bitmap bitmap, boolean darkGlass, int scrimPercent) {
            this.bitmap = bitmap;
            updateScrim(darkGlass, scrimPercent);
        }

        public void updateScrim(boolean darkGlass, int scrimPercent) {
            this.darkGlass = darkGlass;
            this.scrimPercent = clampScrim(scrimPercent);
            basePaint.setColor(darkGlass ? BG : 0xFFF4F7F3);
            int alpha = Math.round(255f * (this.scrimPercent / 100f));
            scrimPaint.setColor(darkGlass
                    ? Color.argb(alpha, 10, 15, 18)
                    : Color.argb(alpha, 244, 248, 245));
            invalidateSelf();
        }

        public int scrimPercent() {
            return scrimPercent;
        }

        public boolean isDarkGlass() {
            return darkGlass;
        }

        @Override
        protected void onBoundsChange(Rect bounds) {
            super.onBoundsChange(bounds);
            cropMatrix.reset();
            if (bitmap == null || bitmap.isRecycled()) return;
            int bw = bitmap.getWidth();
            int bh = bitmap.getHeight();
            int vw = bounds.width();
            int vh = bounds.height();
            if (bw <= 0 || bh <= 0 || vw <= 0 || vh <= 0) return;

            float scale = Math.max(vw / (float) bw, vh / (float) bh);
            float dx = bounds.left + (vw - bw * scale) * 0.5f;
            float dy = bounds.top + (vh - bh * scale) * 0.5f;
            cropMatrix.setScale(scale, scale);
            cropMatrix.postTranslate(dx, dy);
        }

        @Override
        public void draw(Canvas canvas) {
            Rect bounds = getBounds();
            if (bounds.isEmpty()) return;
            canvas.drawRect(bounds, basePaint);
            if (bitmap != null && !bitmap.isRecycled()) {
                int save = canvas.save();
                canvas.clipRect(bounds);
                canvas.drawBitmap(bitmap, cropMatrix, bitmapPaint);
                canvas.restoreToCount(save);
            }
            canvas.drawRect(bounds, scrimPaint);
        }

        @Override
        public void setAlpha(int alpha) {
            bitmapPaint.setAlpha(alpha);
            invalidateSelf();
        }

        @Override
        public void setColorFilter(ColorFilter colorFilter) {
            bitmapPaint.setColorFilter(colorFilter);
            invalidateSelf();
        }

        @Override
        @SuppressWarnings("deprecation")
        public int getOpacity() {
            return PixelFormat.OPAQUE;
        }
    }
}
