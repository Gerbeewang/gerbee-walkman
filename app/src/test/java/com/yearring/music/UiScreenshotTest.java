package com.yearring.music;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Shader;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.app.AlertDialog;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.os.Looper;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;

import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowAlertDialog;

/**
 * Renders the production Android View trees with Robolectric's native Skia backend.
 * Screenshots exclude system bars. Songs, original lyric lines and cover drawings are
 * fictional fixtures; no server is contacted and no real user's preferences are opened.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public class UiScreenshotTest {
    @Test
    @Config(qualifiers = "w393dp-h852dp-notnight-xhdpi")
    public void renderRegularDarkPhone() throws Exception {
        renderScreens("dark-393x852", MusicTheme.Mode.DARK, 393, 852);
    }

    @Test
    @Config(qualifiers = "w393dp-h852dp-night-xhdpi")
    public void renderRegularLightPhone() throws Exception {
        renderScreens("light-393x852", MusicTheme.Mode.LIGHT, 393, 852);
    }

    @Test
    @Config(qualifiers = "w320dp-h568dp-notnight-xhdpi")
    public void renderSmallPhoneAndKeepPlaybackControlsVisible() throws Exception {
        renderScreens("dark-320x568", MusicTheme.Mode.DARK, 320, 568);
    }

    @Test
    @Config(qualifiers = "w393dp-h852dp-notnight-xhdpi")
    public void renderCustomWallpaperPhone() throws Exception {
        Context application = RuntimeEnvironment.getApplication();
        MusicTheme.Mode previous = MusicTheme.preference(application);
        Bitmap customWall = Bitmap.createBitmap(360, 640, Bitmap.Config.ARGB_8888);
        Canvas wallCanvas = new Canvas(customWall);
        new SpecimenArtwork(2).setBounds(0, 0, 360, 640);
        SpecimenArtwork art = new SpecimenArtwork(2);
        art.setBounds(0, 0, 360, 640);
        art.draw(wallCanvas);
        try {
            MusicTheme.saveCustomWallpaperBitmap(application, customWall);
            renderThemedScreens("custom-393x852", MusicTheme.Mode.CUSTOM, 393, 852);
        } finally {
            customWall.recycle();
            MusicTheme.clearCustomWallpaper(application);
            MusicTheme.setPreference(application, previous);
        }
    }

    private void renderScreens(String size, MusicTheme.Mode mode, int widthDp, int heightDp) throws Exception {
        Context application = RuntimeEnvironment.getApplication();
        MusicTheme.Mode previous = MusicTheme.preference(application);
        MusicTheme.setPreference(application, mode);
        try {
            renderThemedScreens(size, mode, widthDp, heightDp);
        } finally {
            // Keep each fixture self-contained, even when the runner reuses a sandbox.
            MusicTheme.setPreference(application, previous);
        }
    }

    private void renderThemedScreens(String size, MusicTheme.Mode mode, int widthDp, int heightDp) throws Exception {
        ServiceController<PlaybackService> service = Robolectric.buildService(PlaybackService.class).create();
        Shadows.shadowOf(RuntimeEnvironment.getApplication()).setComponentNameAndServiceForBindService(
                new ComponentName(RuntimeEnvironment.getApplication(), PlaybackService.class),
                service.get().onBind(new Intent()));
        ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class);
        MainActivity activity = controller.get();
        // Replace background work before onCreate. Robolectric owns an isolated app data
        // directory, so CredentialStore sees empty test preferences, never device settings.
        Field ioField = MainActivity.class.getDeclaredField("io");
        ioField.setAccessible(true);
        ((ExecutorService) ioField.get(activity)).shutdownNow();
        ioField.set(activity, new NoBackgroundWork());
        NowPlayingView player = null;
        try {
            controller.create().start().resume().visible();
            assertFalse("The fixture must start without credentials",
                    new CredentialStore(activity).load().isComplete());
            ViewGroup root = (ViewGroup) field(activity, "root");
            if (mode == MusicTheme.Mode.CUSTOM) {
                assertTrue("Custom mode must activate the custom wallpaper palette",
                        MusicTheme.palette(activity).customWallpaper);
                assertTrue("Custom mode must install WallpaperDrawable on root",
                        root.getBackground() instanceof MusicTheme.WallpaperDrawable);
            } else {
                assertEquals("Explicit choice must override the opposite system theme",
                        mode == MusicTheme.Mode.DARK, MusicTheme.palette(activity).dark);
                assertEquals("The activity host must use the selected palette",
                        MusicTheme.palette(activity).BG, ((ColorDrawable) root.getBackground()).getColor());
            }
            render(root, "login-" + size, widthDp, heightDp);

            invoke(activity, "showMain", new Class<?>[0]);
            LinearLayout results = root.findViewWithTag("song_results");
            assertNotNull("Discover must expose its song list", results);
            List<Song> songs = sampleSongs();
            invoke(activity, "renderSongs", new Class<?>[]{LinearLayout.class, List.class, boolean.class},
                    results, songs, false);
            for (int i = 0; i < songs.size(); i++) {
                View row = root.findViewWithTag("song:" + songs.get(i).id);
                ImageView cover = firstOfType(row, ImageView.class);
                if (cover != null) cover.setImageDrawable(new SpecimenArtwork(i));
            }
            activity.onTrackChanged(songs.get(0));
            activity.onPlaybackChanged(true, false);
            idleMain();
            ((ImageView) field(activity, "miniCover")).setImageDrawable(new SpecimenArtwork(0));
            render(root, "discover-" + size, widthDp, heightDp);

            Field currentSong = PlaybackService.class.getDeclaredField("currentSong");
            currentSong.setAccessible(true);
            currentSong.set(service.get(), songs.get(0));
            activity.onProgress(74000, 238000);
            activity.onLyricsLoaded(sampleLyrics());
            idleMain();
            invoke(activity, "openPlayer", new Class<?>[0]);
            player = (NowPlayingView) field(activity, "nowPlayingView");
            assertNotNull("The real activity should open the new player", player);
            assertEquals("Opening the player must restore cached service progress", 74000,
                    firstOfType(player, android.widget.SeekBar.class).getProgress());
            player.setPlayback(true, false);
            player.artworkView().setImageDrawable(new SpecimenArtwork(0));
            render(player, "player-cover-" + size, widthDp, heightDp);
            assertPlayerControlsVisible(player);
            assertTrue("Cover must retain a useful size on small screens",
                    player.artworkView().getHeight() >= dp(player, 120));

            View lyricsTab = described(player, "查看歌词");
            assertNotNull(lyricsTab);
            assertTrue(lyricsTab.performClick());
            player.setActiveLyricLine(2);
            render(player, "player-lyrics-" + size, widthDp, heightDp);
            assertPlayerControlsVisible(player);
            LyricsView lyrics = firstOfType(player, LyricsView.class);
            assertNotNull(lyrics);
            assertTrue("Lyrics need their own visible viewport",
                    lyrics.getHeight() >= dp(player, 120));

            // Dispatch a real drag through the production ScrollView so the manual
            // browsing screenshot includes its actual return-to-current-lyric button.
            ScrollView scroll = firstOfType(lyrics, ScrollView.class);
            assertNotNull(scroll);
            dragUp(scroll);
            assertFalse("Dragging lyrics must pause automatic following", lyrics.isFollowingPlayback());
            player.setActiveLyricLine(3);
            render(player, "player-lyrics-browsing-" + size, widthDp, heightDp);
            assertPlayerControlsVisible(player);

            described(player, "收起播放器").performClick();
            idleMain();
            player = null;
            Field activeTab = MainActivity.class.getDeclaredField("activeTab");
            activeTab.setAccessible(true);
            activeTab.setInt(activity, 3);
            Field config = MainActivity.class.getDeclaredField("config");
            config.setAccessible(true);
            config.set(activity, new ServerConfig("https://music.example.com", "gerbee", "", false));
            invoke(activity, "showMain", new Class<?>[0]);
            activity.onPlaybackChanged(true, false);
            idleMain();
            ((ImageView) field(activity, "miniCover")).setImageDrawable(new SpecimenArtwork(0));
            View themePicker = root.findViewWithTag("theme_picker");
            assertNotNull("Settings must expose the user's theme preference", themePicker);
            View checkUpdate = root.findViewWithTag("check_update");
            assertNotNull("Settings must expose the in-app update button", checkUpdate);
            View supportAuthor = root.findViewWithTag("support_author");
            assertNotNull("Settings must expose the Buy Author a Coffee entry below server test", supportAuthor);
            View uploadWallpaper = root.findViewWithTag("upload_wallpaper");
            assertNotNull("Settings must expose the custom wallpaper upload button", uploadWallpaper);
            render(root, "settings-" + size, widthDp, heightDp);

            assertTrue(supportAuthor.performClick());
            android.app.Dialog supportDialog = (android.app.Dialog) field(activity, "supportAuthorDialog");
            assertNotNull("Support Author button must open the QR showcase dialog", supportDialog);
            assertTrue(supportDialog.isShowing());
            View supportRoot = supportDialog.getWindow().getDecorView();
            ImageView wechatQr = supportRoot.findViewWithTag("qr_wechat");
            ImageView alipayQr = supportRoot.findViewWithTag("qr_alipay");
            assertNotNull("WeChat Pay QR must be shown", wechatQr);
            assertNotNull("Alipay QR must be shown", alipayQr);
            assertNotNull(wechatQr.getDrawable());
            assertNotNull(alipayQr.getDrawable());
            render(supportRoot, "support-author-" + size, widthDp, heightDp);
            supportDialog.dismiss();
            assertTrue(themePicker.performClick());
            AlertDialog pickerDialog = ShadowAlertDialog.getLatestAlertDialog();
            assertNotNull("Theme preference must open a native selection dialog", pickerDialog);
            assertEquals("Dark, light, system and custom image must all be available", 4,
                    pickerDialog.getListView().getAdapter().getCount());
            pickerDialog.dismiss();
        } finally {
            if (player != null) player.release();
            controller.pause().stop().destroy();
            service.destroy();
        }
    }

    private static void render(View view, String name, int widthDp, int heightDp) throws Exception {
        int width = dp(view, widthDp);
        int height = dp(view, heightDp);
        // The second pass applies padding/cover sizes derived from the first measured size.
        for (int i = 0; i < 2; i++) {
            view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
            view.layout(0, 0, width, height);
            idleMain();
        }
        Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        try {
            view.draw(new Canvas(bitmap));
            assertEquals(width, bitmap.getWidth());
            assertEquals(height, bitmap.getHeight());
            Set<Integer> colors = new HashSet<>();
            int opaque = 0;
            int sampled = 0;
            for (int y = 0; y < height; y += 8) {
                for (int x = 0; x < width; x += 8) {
                    int color = bitmap.getPixel(x, y);
                    colors.add(color);
                    if (Color.alpha(color) > 0) opaque++;
                    sampled++;
                }
            }
            assertTrue(name + " must contain rendered content, not a legacy blank bitmap", colors.size() > 20);
            assertTrue(name + " must have a painted background", opaque > sampled * 0.95);
            File module = new File(System.getProperty("user.dir"));
            if (!new File(module, "src/main/AndroidManifest.xml").isFile()) module = new File(module, "app");
            File directory = new File(module, "build/ui-preview");
            assertTrue(directory.isDirectory() || directory.mkdirs());
            try (FileOutputStream output = new FileOutputStream(new File(directory, name + ".png"))) {
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output));
            }
        } finally {
            bitmap.recycle();
        }
    }

    private static void assertPlayerControlsVisible(NowPlayingView player) {
        for (String description : List.of("收起播放器", "查看歌词", "播放进度", "上一首", "暂停", "下一首", "选择均衡器", "选择播放速度")) {
            View control = described(player, description);
            assertNotNull(description, control);
            assertEquals(description, View.VISIBLE, control.getVisibility());
            // Hit bounds live in the parent, independent of a TextView's internal
            // horizontal text scroll (single-line, center-aligned labels can scroll).
            Rect bounds = new Rect(control.getLeft(), control.getTop(), control.getRight(), control.getBottom());
            player.offsetDescendantRectToMyCoords((View) control.getParent(), bounds);
            assertTrue(description + " must have a nonzero hit area", bounds.width() > 0 && bounds.height() > 0);
            assertTrue(description + " is clipped by the screen: " + bounds,
                    bounds.left >= 0 && bounds.top >= 0 && bounds.right <= player.getWidth()
                            && bounds.bottom <= player.getHeight());
        }
    }

    private static void dragUp(ScrollView scroll) {
        long start = SystemClock.uptimeMillis();
        float x = scroll.getWidth() / 2f;
        float from = scroll.getHeight() * 0.80f;
        touch(scroll, start, start, MotionEvent.ACTION_DOWN, x, from);
        touch(scroll, start, start + 80, MotionEvent.ACTION_MOVE, x, from - dp(scroll, 32));
        touch(scroll, start, start + 160, MotionEvent.ACTION_MOVE, x, Math.max(1, from - dp(scroll, 110)));
        touch(scroll, start, start + 240, MotionEvent.ACTION_CANCEL, x, Math.max(1, from - dp(scroll, 110)));
        idleMain();
    }

    private static void touch(View view, long start, long time, int action, float x, float y) {
        MotionEvent event = MotionEvent.obtain(start, time, action, x, y, 0);
        try { view.dispatchTouchEvent(event); } finally { event.recycle(); }
    }

    private static List<Song> sampleSongs() {
        String[] titles = {"慢行星", "雨后的街道", "把夜色留给风", "远方来信", "晨光停靠", "日落之前"};
        String[] artists = {"低空漫游", "四点半乐队", "林间电台", "远山", "微光计划", "低空漫游"};
        List<Song> result = new ArrayList<>();
        for (int i = 0; i < titles.length; i++) {
            result.add(new Song("ui-fixture-" + i, titles[i], artists[i], "夜航手记", "", "独立流行",
                    2026, 238, false, "flac", "audio/flac", "2026-10-10T00:00:00Z"));
        }
        return result;
    }

    private static LyricsDocument sampleLyrics() {
        // Original fixture text, deliberately including one wrapping line.
        String[] lines = {"灯光轻轻落在窗边", "我们放慢了时间", "让晚风陪着旋律向前", "经过每一条安静的街",
                "把今天的忙碌留在身后", "听一颗慢行的星", "在长夜里慢慢靠近", "天亮以前还有歌声", "陪你走到下一站"};
        List<LyricsDocument.Line> lyrics = new ArrayList<>();
        for (int i = 0; i < lines.length; i++) lyrics.add(new LyricsDocument.Line(i * 12000L, lines[i]));
        return new LyricsDocument(lyrics, true);
    }

    private static int dp(View view, int value) {
        return Math.round(value * view.getResources().getDisplayMetrics().density);
    }

    private static void idleMain() { Shadows.shadowOf(Looper.getMainLooper()).idle(); }

    private static Object field(Object target, String name) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(target);
    }

    private static Object invoke(Object target, String name, Class<?>[] types, Object... values) throws Exception {
        Method method = target.getClass().getDeclaredMethod(name, types);
        method.setAccessible(true);
        return method.invoke(target, values);
    }

    private static View described(View root, String description) {
        if (description.contentEquals(root.getContentDescription() == null ? "" : root.getContentDescription())) return root;
        if (root instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) root;
            for (int i = 0; i < group.getChildCount(); i++) {
                View result = described(group.getChildAt(i), description);
                if (result != null) return result;
            }
        }
        return null;
    }

    private static <T extends View> T firstOfType(View root, Class<T> type) {
        if (root == null) return null;
        if (type.isInstance(root)) return type.cast(root);
        if (root instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) root;
            for (int i = 0; i < group.getChildCount(); i++) {
                T result = firstOfType(group.getChildAt(i), type);
                if (result != null) return result;
            }
        }
        return null;
    }

    private static final class NoBackgroundWork extends AbstractExecutorService {
        private boolean shutdown;
        @Override public void shutdown() { shutdown = true; }
        @Override public List<Runnable> shutdownNow() { shutdown = true; return List.of(); }
        @Override public boolean isShutdown() { return shutdown; }
        @Override public boolean isTerminated() { return shutdown; }
        @Override public boolean awaitTermination(long timeout, TimeUnit unit) { return shutdown; }
        @Override public void execute(Runnable command) { /* Network/background work is intentionally not run. */ }
    }

    private static final class NoPlayerActions implements NowPlayingView.Actions {
        @Override public void close() { }
        @Override public void more() { }
        @Override public void previous() { }
        @Override public void toggle() { }
        @Override public void next() { }
        @Override public void seekTo(int positionMs) { }
        @Override public void chooseMode() { }
        @Override public void chooseEqualizer() { }
        @Override public void chooseSpeed() { }
    }

    /** Fictional cover asset only; all surrounding UI is rendered by production Views. */
    private static final class SpecimenArtwork extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int variant;
        SpecimenArtwork(int variant) { this.variant = variant; }

        @Override public void draw(Canvas canvas) {
            Rect b = getBounds();
            float w = b.width(), h = b.height();
            int[][] palette = {{0xFF536D69, 0xFF132A39}, {0xFF816A70, 0xFF28233B}, {0xFF6C7890, 0xFF172131},
                    {0xFF94866B, 0xFF2C3C3A}, {0xFF54757B, 0xFF242E41}, {0xFF866F5F, 0xFF342333}};
            int[] colors = palette[variant % palette.length];
            paint.setStyle(Paint.Style.FILL);
            paint.setShader(new LinearGradient(b.left, b.top, b.right, b.bottom, colors[0], colors[1], Shader.TileMode.CLAMP));
            canvas.drawRect(b, paint);
            paint.setShader(null);
            paint.setColor(0xFFE6D8B4);
            canvas.drawCircle(b.left + w * .64f, b.top + h * .33f, w * .19f, paint);
            paint.setColor(0x33283436);
            canvas.drawCircle(b.left + w * .72f, b.top + h * .29f, w * .19f, paint);
            Path hill = new Path();
            hill.moveTo(b.left, b.top + h * .77f);
            hill.cubicTo(b.left + w * .2f, b.top + h * .51f, b.left + w * .44f, b.top + h * .68f, b.right, b.top + h * .54f);
            hill.lineTo(b.right, b.bottom);
            hill.lineTo(b.left, b.bottom);
            hill.close();
            paint.setColor(0xFF183A39);
            canvas.drawPath(hill, paint);
            paint.setColor(0x6685B2A5);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(Math.max(1, w * .002f));
            for (int i = 0; i < 7; i++) {
                float y = b.top + h * (.76f + i * .027f);
                Path ripple = new Path();
                ripple.moveTo(b.left, y);
                ripple.cubicTo(b.left + w * .38f, y - h * .08f, b.left + w * .62f, y + h * .04f, b.right, y - h * .05f);
                canvas.drawPath(ripple, paint);
            }
            paint.setStyle(Paint.Style.FILL);
        }

        @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); invalidateSelf(); }
        @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); invalidateSelf(); }
        @Override public int getOpacity() { return PixelFormat.OPAQUE; }
    }
}
