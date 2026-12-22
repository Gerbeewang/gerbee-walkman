package com.yearring.music;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.os.Looper;

import androidx.media3.common.Player;
import androidx.media3.exoplayer.ExoPlayer;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import org.robolectric.util.ReflectionHelpers;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {28, 35}, manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
public class PlaybackServiceModeTest {
    private LoopbackSubsonicServer server;
    private ServiceController<PlaybackService> controller;
    private PlaybackService service;
    private SubsonicClient client;
    private ControlledExecutor requests;
    private volatile String response;
    private final AtomicInteger libraryRequests = new AtomicInteger();
    private final List<String> errors = new ArrayList<>();
    private final List<String> modeNotifications = new ArrayList<>();
    private Song first;
    private Song second;
    private Song third;
    private FakePlayer player;

    @Before
    public void setUp() throws Exception {
        first = song("track-1");
        second = song("track-2");
        third = song("track-3");
        setLibrary(Compat.listOf(first, second, third));
        server = new LoopbackSubsonicServer(uri -> {
            String path = uri.split("\\?", 2)[0];
            if (path.endsWith("/search3.view")) libraryRequests.incrementAndGet();
            return response;
        });
        client = new SubsonicClient(new ServerConfig(
                "http://127.0.0.1:" + server.port(), "test", "test", false));
        controller = Robolectric.buildService(PlaybackService.class).create();
        service = controller.get();
        ExecutorService original = ReflectionHelpers.getField(service, "radioExecutor");
        original.shutdownNow();
        requests = new ControlledExecutor();
        ReflectionHelpers.setField(service, "radioExecutor", requests);
        service.setClient(client);
        setCurrentAndQueue(first, second, third);
        player = installPlayer(true);
        service.addListener(new PlaybackService.Listener() {
            @Override public void onTrackChanged(Song song) { }
            @Override public void onPlaybackChanged(boolean playing, boolean loading) { }
            @Override public void onProgress(int position, int duration) { }
            @Override public void onModeChanged(String mode) { modeNotifications.add(mode); }
            @Override public void onLyricsLoaded(LyricsDocument lyrics) { }
            @Override public void onLyricLineChanged(int index, String text) { }
            @Override public void onPlaybackError(String message) { errors.add(message); }
        });
        modeNotifications.clear();
    }

    @After
    public void tearDown() {
        if (controller != null) controller.destroy();
        if (server != null) server.close();
    }

    @Test
    public void threeModesSwitchLabelsAndDescriptionsCleanly() {
        assertEquals("顺序播放", service.modeLabel());
        assertEquals("顺序播放", service.modeDescription());

        service.switchToPureRandom();
        assertEquals("完全随机", service.modeLabel());
        assertEquals("完全随机", service.modeDescription());

        service.switchToRepeatOne();
        assertEquals("单曲循环", service.modeLabel());
        assertEquals("单曲循环", service.modeDescription());

        service.switchToSequential();
        assertEquals("顺序播放", service.modeLabel());
        assertEquals(Compat.listOf("完全随机", "单曲循环", "顺序播放"), modeNotifications);
    }

    @Test
    public void repeatOneReplaysCurrentTrackFromBeginningWithoutChangingCurrentSong() {
        player.position = 179_500L;
        player.playing = false;
        player.playWhenReady = false;
        service.switchToRepeatOne();

        ReflectionHelpers.setField(service, "client", null);
        service.replayCurrentTrack();

        assertSame(first, service.current());
        assertEquals("单曲循环", service.modeLabel());
        assertEquals(1, player.seekCalls);
        assertEquals(0L, player.position);
        assertEquals(1, player.playCalls);
        assertTrue(player.playing);
        assertEquals(0, player.releaseCalls);
    }

    @Test
    public void manualNextAndPreviousInRepeatOneAdvanceQueueWhileKeepingRepeatOneMode() {
        service.switchToRepeatOne();
        assertEquals("单曲循环", service.modeLabel());

        navigateWithoutOpeningStream(service::next);
        assertSame(second, service.current());
        assertEquals("单曲循环", service.modeLabel());

        navigateWithoutOpeningStream(service::next);
        assertSame(third, service.current());
        assertEquals("单曲循环", service.modeLabel());

        navigateWithoutOpeningStream(service::previous);
        assertSame(second, service.current());
        assertEquals("单曲循环", service.modeLabel());
    }

    @Test
    public void repeatOneWithEmptyQueueReplaysCurrentTrackOnManualSkip() {
        List<Song> queue = ReflectionHelpers.getField(service, "sequenceQueue");
        queue.clear();
        ReflectionHelpers.setField(service, "currentSong", second);
        ReflectionHelpers.setField(service, "client", null);
        service.switchToRepeatOne();
        player.position = 88_000L;

        service.next();
        assertSame(second, service.current());
        assertEquals(0L, player.position);
        assertEquals(1, player.seekCalls);

        player.position = 45_000L;
        service.previous();
        assertSame(second, service.current());
        assertEquals(0L, player.position);
        assertEquals(2, player.seekCalls);
    }

    @Test
    public void pureRandomHistoryReturnsToSelectedSongsAndReplaysForwardBeforeDrawingAgain() throws Exception {
        Song fourth = song("track-4");
        setLibrary(Compat.listOf(first, second, third, fourth));
        setCurrentAndQueue(first);
        service.switchToPureRandom();

        service.next();
        completeSelectionWithoutOpeningStream();
        Song pick1 = service.current();
        service.next();
        completeSelectionWithoutOpeningStream();
        Song pick2 = service.current();
        assertNotEquals(pick1.id, pick2.id);
        int calls = libraryRequests.get();

        navigateWithoutOpeningStream(service::previous);
        assertSame(pick1, service.current());
        navigateWithoutOpeningStream(service::previous);
        assertSame(first, service.current());
        navigateWithoutOpeningStream(service::previous);
        assertSame("Oldest entry must stay on first track", first, service.current());

        navigateWithoutOpeningStream(service::next);
        assertSame(pick1, service.current());
        navigateWithoutOpeningStream(service::next);
        assertSame(pick2, service.current());
        assertEquals(calls, libraryRequests.get());
        assertEquals(0, requests.size());

        service.next();
        assertEquals("End of history must draw a new random track", 1, requests.size());
        completeSelectionWithoutOpeningStream();
        assertNotEquals(pick2.id, service.current().id);
        assertTrue(errors.isEmpty());
    }

    @Test
    public void previousDuringPendingRandomSelectionCancelsItAndPreservesForwardHistory() {
        service.switchToPureRandom();
        service.next();
        completeSelectionWithoutOpeningStream();
        Song selected = service.current();
        service.next();
        assertTrue(pending());

        navigateWithoutOpeningStream(service::previous);
        assertSame(first, service.current());
        requests.runNext();
        drainCallbacks();
        assertSame(first, service.current());
        assertFalse(pending());

        navigateWithoutOpeningStream(service::next);
        assertSame(selected, service.current());
        assertEquals(0, requests.size());
    }

    @Test
    public void inFlightRandomResponseAfterServiceDestructionCannotRestartPlayback() {
        service.switchToPureRandom();
        service.next();
        Runnable inFlight = requests.takeNext();
        controller.destroy();
        controller = null;

        inFlight.run();
        drainCallbacks();

        assertSame(first, service.current());
        assertFalse(pending());
        assertEquals(0, player.playCalls);
        assertEquals(1, player.releaseCalls);
        assertTrue(errors.isEmpty());
    }

    private void navigateWithoutOpeningStream(Runnable navigation) {
        ReflectionHelpers.setField(service, "client", null);
        navigation.run();
        ReflectionHelpers.setField(service, "client", client);
    }

    private void completeSelectionWithoutOpeningStream() {
        ReflectionHelpers.setField(service, "client", null);
        requests.runNext();
        drainCallbacks();
        ReflectionHelpers.setField(service, "client", client);
    }

    private void drainCallbacks() {
        shadowOf(Looper.getMainLooper()).idle();
    }

    private boolean pending() {
        return ReflectionHelpers.getField(service, "radioRequestPending");
    }

    private void setLibrary(List<Song> songs) throws Exception {
        JSONArray values = new JSONArray();
        for (Song song : songs) values.put(song.toJson());
        response = new JSONObject().put("subsonic-response", new JSONObject().put("status", "ok")
                .put("searchResult3", new JSONObject().put("song", values))).toString();
    }

    private void setCurrentAndQueue(Song... songs) {
        List<Song> queue = ReflectionHelpers.getField(service, "sequenceQueue");
        queue.clear();
        queue.addAll(Compat.listOf(songs));
        ReflectionHelpers.setField(service, "sequenceIndex", 0);
        ReflectionHelpers.setField(service, "currentSong", songs[0]);
        long revision = ReflectionHelpers.getField(service, "sequenceQueueRevision");
        ReflectionHelpers.setField(service, "sequenceQueueRevision", revision + 1);
    }

    private static Song song(String id) {
        return new Song(id, id + " title", "artist", "album", "", "Pop",
                2020, 180, false, "mp3", "audio/mpeg", "");
    }

    private FakePlayer installPlayer(boolean playing) {
        FakePlayer fake = new FakePlayer();
        fake.playing = playing;
        fake.playWhenReady = playing;
        ExoPlayer proxy = (ExoPlayer) Proxy.newProxyInstance(ExoPlayer.class.getClassLoader(),
                new Class<?>[]{ExoPlayer.class}, fake);
        ReflectionHelpers.setField(service, "player", proxy);
        return fake;
    }

    private static final class FakePlayer implements InvocationHandler {
        boolean playing;
        boolean playWhenReady;
        long position = 12_000L;
        int pauseCalls;
        int playCalls;
        int seekCalls;
        int releaseCalls;

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            return switch (method.getName()) {
                case "isPlaying" -> playing;
                case "getPlayWhenReady" -> playWhenReady;
                case "getPlaybackState" -> Player.STATE_READY;
                case "getCurrentPosition" -> position;
                case "getDuration" -> 180_000L;
                case "pause" -> { pauseCalls++; playing = false; playWhenReady = false; yield null; }
                case "play" -> { playCalls++; playing = true; playWhenReady = true; yield null; }
                case "seekTo" -> { seekCalls++; position = ((Number) args[0]).longValue(); yield null; }
                case "release" -> { releaseCalls++; yield null; }
                case "toString" -> "ModeTestFakeExoPlayer";
                case "hashCode" -> System.identityHashCode(proxy);
                case "equals" -> proxy == args[0];
                default -> throw new AssertionError("Unexpected player call: " + method);
            };
        }
    }

    private static final class ControlledExecutor extends AbstractExecutorService {
        private final Queue<Runnable> tasks = new ArrayDeque<>();
        private boolean shutdown;
        int size() { return tasks.size(); }
        Runnable takeNext() { return tasks.remove(); }
        void runNext() { takeNext().run(); }
        @Override public void execute(Runnable command) { tasks.add(command); }
        @Override public void shutdown() { shutdown = true; }
        @Override public List<Runnable> shutdownNow() {
            shutdown = true;
            List<Runnable> remaining = new ArrayList<>(tasks);
            tasks.clear();
            return remaining;
        }
        @Override public boolean isShutdown() { return shutdown; }
        @Override public boolean isTerminated() { return shutdown && tasks.isEmpty(); }
        @Override public boolean awaitTermination(long timeout, TimeUnit unit) { return isTerminated(); }
    }
}
