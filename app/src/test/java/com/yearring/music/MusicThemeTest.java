package com.yearring.music;

import static org.junit.Assert.*;

import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.os.Looper;
import android.view.View;

import androidx.media3.common.Player;
import androidx.media3.exoplayer.ExoPlayer;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.After;
import org.junit.Before;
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
import org.robolectric.util.ReflectionHelpers;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {28, 35})
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public class MusicThemeTest {
    private Context application;

    @Before public void clearChoice() {
        application = RuntimeEnvironment.getApplication();
        MusicTheme.clearCustomWallpaper(application);
        application.getSharedPreferences("gerbee_appearance", Context.MODE_PRIVATE).edit().clear().commit();
    }

    @After public void restoreDefault() {
        MusicTheme.clearCustomWallpaper(application);
        MusicTheme.setPreference(application, MusicTheme.Mode.DARK);
    }

    @Test public void defaultRetainsDarkAppearanceEvenInDaytime() {
        assertEquals(MusicTheme.Mode.DARK, MusicTheme.preference(application));
        assertTrue(MusicTheme.palette(system(false)).dark);
    }

    @Test public void explicitLightChoiceOverridesSystemNightAndPersistsAcrossContexts() {
        MusicTheme.setPreference(application, MusicTheme.Mode.LIGHT);
        assertEquals(MusicTheme.Mode.LIGHT, MusicTheme.preference(system(true)));
        assertFalse(MusicTheme.palette(system(true)).dark);
        assertEquals("浅色", MusicTheme.preferenceLabel(application));
    }

    @Test public void explicitDarkChoiceOverridesSystemDaytime() {
        MusicTheme.setPreference(application, MusicTheme.Mode.DARK);
        assertTrue(MusicTheme.palette(system(false)).dark);
    }

    @Test public void systemChoiceRespondsToBothDayAndNightWithoutChangingThePreference() {
        MusicTheme.setPreference(application, MusicTheme.Mode.SYSTEM);
        assertFalse(MusicTheme.palette(system(false)).dark);
        assertTrue(MusicTheme.palette(system(true)).dark);
        assertEquals(MusicTheme.Mode.SYSTEM, MusicTheme.preference(application));
    }

    @Test public void newPlayerAndLyricsViewsUseTheSavedChoiceWithoutRecoloringOldViews() {
        NowPlayingView dark = new NowPlayingView(application);
        MusicTheme.setPreference(application, MusicTheme.Mode.LIGHT);
        NowPlayingView light = new NowPlayingView(application);
        LyricsView lightLyrics = new LyricsView(application);
        assertNotEquals(background(dark), background(light));
        assertEquals(MusicTheme.palette(application).BG, background(light));
        assertEquals(background(light), background(lightLyrics));
        dark.release();
        light.release();
        lightLyrics.release();
    }

    @Test public void selectingAThemeRecreatesTheActivityAndRetainsTabAndPlayingService() {
        ServiceController<PlaybackService> serviceController = Robolectric.buildService(PlaybackService.class).create();
        PlaybackService service = serviceController.get();
        AtomicInteger transportCalls = new AtomicInteger();
        ExoPlayer player = (ExoPlayer) Proxy.newProxyInstance(ExoPlayer.class.getClassLoader(),
                new Class<?>[]{ExoPlayer.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "isPlaying", "getPlayWhenReady" -> true;
                    case "getPlaybackState" -> Player.STATE_READY;
                    case "getCurrentPosition" -> 42_000L;
                    case "getDuration" -> 180_000L;
                    case "pause", "play", "release" -> { transportCalls.incrementAndGet(); yield null; }
                    case "toString" -> "theme-playing-fixture";
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> throw new AssertionError("Unexpected playback call: " + method);
                });
        ReflectionHelpers.setField(service, "player", player);
        Song song = new Song("theme-song", "Test", "Artist", "Album", "", "Folk",
                2020, 180, false, "mp3", "audio/mpeg", "");
        ReflectionHelpers.setField(service, "currentSong", song);
        Shadows.shadowOf(RuntimeEnvironment.getApplication()).setComponentNameAndServiceForBindService(
                new ComponentName(application, PlaybackService.class), service.onBind(new Intent()));
        ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup().visible();
        try {
            MainActivity original = controller.get();
            ReflectionHelpers.setField(original, "activeTab", 3);
            ReflectionHelpers.callInstanceMethod(original, "showMain");
            View root = ReflectionHelpers.getField(original, "root");
            assertTrue(root.findViewWithTag("theme_picker").performClick());
            AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
            dialog.getListView().performItemClick(null, 1, 1);
            Shadows.shadowOf(Looper.getMainLooper()).idle();

            MainActivity recreated = controller.get();
            assertNotSame(original, recreated);
            assertEquals(MusicTheme.Mode.LIGHT, MusicTheme.preference(recreated));
            assertEquals(3, (int) ReflectionHelpers.getField(recreated, "activeTab"));
            View newRoot = ReflectionHelpers.getField(recreated, "root");
            assertEquals(MusicTheme.palette(recreated).BG, background(newRoot));
            assertSame(song, service.current());
            assertSame(player, ReflectionHelpers.getField(service, "player"));
            assertTrue(service.isPlaying());
            assertEquals("Appearance changes must not call playback transport methods", 0, transportCalls.get());
        } finally {
            controller.pause().stop().destroy();
            serviceController.destroy();
        }
    }

    @Test public void savingCustomWallpaperActivatesFrostedPaletteAndAutoAdaptsToBrightness() throws Exception {
        Bitmap darkPhoto = solidBitmap(160, 240, Color.rgb(18, 28, 42));
        ByteArrayOutputStream darkStream = new ByteArrayOutputStream();
        assertTrue(darkPhoto.compress(Bitmap.CompressFormat.PNG, 100, darkStream));
        darkPhoto.recycle();

        MusicTheme.saveCustomWallpaper(application, new ByteArrayInputStream(darkStream.toByteArray()));
        assertEquals(MusicTheme.Mode.CUSTOM, MusicTheme.preference(application));
        assertTrue(MusicTheme.hasCustomWallpaper(application));
        assertTrue(MusicTheme.isCustomWallpaperActive(application));
        assertEquals("自定义图片", MusicTheme.preferenceLabel(application));

        MusicTheme.Palette darkGlass = MusicTheme.palette(application);
        assertTrue(darkGlass.customWallpaper);
        assertTrue("A dark photo under AUTO style must choose dark frosted glass", darkGlass.dark);
        assertTrue("Custom wallpaper cards must be translucent", Color.alpha(darkGlass.SURFACE) < 255);

        NowPlayingView customPlayer = new NowPlayingView(application);
        assertTrue(customPlayer.getBackground() instanceof MusicTheme.WallpaperDrawable);
        customPlayer.release();

        Bitmap brightPhoto = solidBitmap(160, 240, Color.rgb(242, 246, 240));
        MusicTheme.saveCustomWallpaperBitmap(application, brightPhoto);
        brightPhoto.recycle();

        MusicTheme.Palette lightGlass = MusicTheme.palette(application);
        assertTrue(lightGlass.customWallpaper);
        assertFalse("A bright photo under AUTO style must choose light frosted glass", lightGlass.dark);

        MusicTheme.setCustomStyle(application, MusicTheme.CustomStyle.DARK_GLASS);
        assertTrue("Explicit DARK_GLASS must override AUTO", MusicTheme.palette(application).dark);

        MusicTheme.clearCustomWallpaper(application);
        assertFalse(MusicTheme.hasCustomWallpaper(application));
        assertEquals(MusicTheme.Mode.DARK, MusicTheme.preference(application));
    }

    @Test public void scrimPercentClampsBoundsAndCorruptUploadLeavesExistingThemeIntact() {
        MusicTheme.setPreference(application, MusicTheme.Mode.LIGHT);
        MusicTheme.setScrimPercent(application, 1);
        assertEquals(MusicTheme.minScrimPercent(), MusicTheme.scrimPercent(application));
        MusicTheme.setScrimPercent(application, 99);
        assertEquals(MusicTheme.maxScrimPercent(), MusicTheme.scrimPercent(application));

        try {
            MusicTheme.saveCustomWallpaper(application, new ByteArrayInputStream(new byte[]{1, 2, 3, 4}));
            fail("Expected corrupt image bytes to be rejected");
        } catch (IOException expected) {
            assertEquals(MusicTheme.Mode.LIGHT, MusicTheme.preference(application));
            assertFalse(MusicTheme.hasCustomWallpaper(application));
        }
    }

    private static Bitmap solidBitmap(int width, int height, int color) {
        Bitmap bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        bmp.eraseColor(color);
        return bmp;
    }

    private Context system(boolean night) {
        Configuration config = new Configuration(application.getResources().getConfiguration());
        config.uiMode = (config.uiMode & ~Configuration.UI_MODE_NIGHT_MASK)
                | (night ? Configuration.UI_MODE_NIGHT_YES : Configuration.UI_MODE_NIGHT_NO);
        return application.createConfigurationContext(config);
    }

    private static int background(View view) { return ((ColorDrawable) view.getBackground()).getColor(); }
}
