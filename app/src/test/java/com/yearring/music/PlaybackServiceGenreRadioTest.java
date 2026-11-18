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

/** Exercises the service request lifecycle against an isolated local Subsonic fixture. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = {28, 35})
@LooperMode(LooperMode.Mode.PAUSED)
public class PlaybackServiceGenreRadioTest {
    private ServiceController<PlaybackService> controller;
    private PlaybackService service;
    private SubsonicClient client;
    private ControlledExecutor requests;
    private LoopbackSubsonicServer server;
    private volatile String response;
    private final AtomicInteger libraryRequests = new AtomicInteger();
    private final AtomicInteger randomRequests = new AtomicInteger();
    private final List<String> errors = new ArrayList<>();
    private Song seed;
    private FakePlayer player;

    @Before public void setUp() throws Exception {
        MediaDiagnostics.clear();
        setLibrary(List.of());
        server = new LoopbackSubsonicServer(uri -> {
            String path = uri.split("\\?", 2)[0];
            if (path.endsWith("/search3.view")) libraryRequests.incrementAndGet();
            if (path.endsWith("/getRandomSongs.view")) randomRequests.incrementAndGet();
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
        seed = song("seed", "Folk");
        setCurrentAndQueue(seed, song("manual", "Rock"));
        player = installPlayer(true);
        service.addListener(new PlaybackService.Listener() {
            @Override public void onTrackChanged(Song song) { }
            @Override public void onPlaybackChanged(boolean playing, boolean loading) { }
            @Override public void onProgress(int position, int duration) { }
            @Override public void onModeChanged(String mode) { }
            @Override public void onLyricsLoaded(LyricsDocument lyrics) { }
            @Override public void onLyricLineChanged(int index, String text) { }
            @Override public void onPlaybackError(String message) { errors.add(message); }
        });
    }

    @After public void tearDown() {
        if (controller != null) controller.destroy();
        if (server != null) server.close();
        MediaDiagnostics.clear();
    }

    @Test public void emptyGenreCannotSilentlyEnableUnfilteredRadio() {
        Song untagged = song("seed", " ");
        setCurrentAndQueue(untagged);

        service.switchToGenreRadio(untagged);
        assertEquals("顺序播放", service.modeLabel());
        service.switchToRadio(null, null, "");

        assertEquals("顺序播放", service.modeLabel());
        assertEquals(0, requests.size());
        assertEquals(0, libraryRequests.get() + randomRequests.get());
        assertFalse(pending());
        assertTrue(player.playing);
    }

    @Test public void enrichedMetadataForTheSameTrackCanSeedTheStation() throws Exception {
        Song untagged = song("seed", "");
        setCurrentAndQueue(untagged);
        setLibrary(List.of(song("folk", "Folk"), song("rock", "Rock")));

        service.switchToGenreRadio(seed);
        service.next();
        completeSelectionWithoutOpeningStream();

        assertEquals("风格随机", service.modeLabel());
        assertEquals("folk", service.current().id);
        assertTrue(errors.isEmpty());
    }

    @Test public void staleMetadataForAnotherTrackCannotChangeMode() {
        service.switchToGenreRadio(song("old-track", "Folk"));
        assertEquals("顺序播放", service.modeLabel());
        assertSame(seed, service.current());
        assertEquals(0, requests.size());
    }

    @Test public void mixedServerResultsAreLocallyFilteredBeforeSelection() throws Exception {
        setLibrary(List.of(seed, song("rock", "Rock"), song("unknown", ""), song("folk", "民谣")));
        service.switchToGenreRadio(seed);
        service.next();
        completeSelectionWithoutOpeningStream();

        assertEquals("folk", service.current().id);
        assertEquals(1, libraryRequests.get());
        assertEquals(0, randomRequests.get());
        assertFalse(pending());
        assertTrue(errors.isEmpty());
    }

    @Test public void noOtherMatchingTrackKeepsCurrentAudioWithoutCrossGenreFallback() throws Exception {
        setLibrary(List.of(seed, song("rock", "Rock")));
        service.switchToGenreRadio(seed);
        service.next();
        requests.runNext();
        drainCallbacks();

        assertSame(seed, service.current());
        assertTrue(player.playing);
        assertEquals(0, player.pauseCalls + player.playCalls + player.releaseCalls);
        assertEquals(0, randomRequests.get());
        assertEquals(1, errors.size());
        assertFalse(pending());
        assertFalse(loading());
    }

    @Test public void nextTapsShareOneRequestAndDoNotPauseOrMarkAudioAsBuffering() {
        service.switchToGenreRadio(seed);
        service.next();
        service.next();
        service.next();

        assertTrue(pending());
        assertFalse(loading());
        assertEquals(1, requests.size());
        assertTrue(player.playing);
        assertEquals(0, player.pauseCalls + player.playCalls);
    }

    @Test public void repeatedNextUsesCachedMatchingLibraryAndAvoidsCurrentSong() throws Exception {
        setLibrary(List.of(seed, song("folk-a", "Folk"), song("folk-b", "Folk"), song("rock", "Rock")));
        service.switchToGenreRadio(seed);
        service.next();
        completeSelectionWithoutOpeningStream();
        String first = service.current().id;
        assertTrue(first.startsWith("folk-"));
        service.next();
        completeSelectionWithoutOpeningStream();

        assertTrue(service.current().id.startsWith("folk-"));
        assertNotEquals(first, service.current().id);
        assertEquals(1, libraryRequests.get());
        assertEquals(0, randomRequests.get());
    }

    @Test public void modeSwitchAllowsNewNextAndOldSuccessCannotClearItsPendingState() throws Exception {
        setLibrary(List.of(seed, song("folk", "Folk")));
        service.switchToGenreRadio(seed);
        service.next();
        service.switchToPureRandom();
        assertFalse(pending());
        service.next();
        assertEquals(2, requests.size());
        ReflectionHelpers.setField(service, "loading", true);

        requests.runNext();
        drainCallbacks();

        assertSame(seed, service.current());
        assertTrue(pending());
        assertTrue(loading());
        assertEquals(0, player.pauseCalls + player.playCalls);
        assertTrue(errors.isEmpty());
    }

    @Test public void choosingAnotherTrackMakesOldSuccessHarmlessToNewPlayerState() throws Exception {
        setLibrary(List.of(seed, song("folk", "Folk")));
        service.switchToGenreRadio(seed);
        service.next();
        service.switchToSequential();
        // Select via the real sequential navigation, stopping only stream preparation.
        ReflectionHelpers.setField(service, "client", null);
        service.next();
        ReflectionHelpers.setField(service, "client", client);
        FakePlayer replacement = installPlayer(false);
        ReflectionHelpers.setField(service, "loading", true);

        requests.runNext();
        drainCallbacks();

        assertEquals("manual", service.current().id);
        assertTrue(loading());
        assertFalse(pending());
        assertFalse(replacement.playing);
        assertEquals(0, replacement.playCalls + replacement.pauseCalls + replacement.releaseCalls);
    }

    @Test public void pauseCancelsPendingSelectionWithoutResumingAfterResponse() throws Exception {
        setLibrary(List.of(seed, song("folk", "Folk")));
        service.switchToGenreRadio(seed);
        service.next();
        service.toggle();
        assertFalse(pending());
        assertFalse(player.playing);

        requests.runNext();
        drainCallbacks();

        assertSame(seed, service.current());
        assertEquals(1, player.pauseCalls);
        assertEquals(0, player.playCalls);
        assertFalse(player.playing);
        assertFalse(loading());
        assertTrue(errors.isEmpty());
    }

    @Test public void pauseAlsoCancelsResultAlreadyWaitingOnMainThread() throws Exception {
        setLibrary(List.of(seed, song("folk", "Folk")));
        service.switchToGenreRadio(seed);
        service.next();
        requests.runNext();
        service.toggle();
        drainCallbacks();

        assertSame(seed, service.current());
        assertFalse(pending());
        assertFalse(player.playing);
        assertEquals(0, player.playCalls);
    }

    @Test public void obsoleteFailureCannotClearNewRequestOrReportAnError() throws Exception {
        response = new JSONObject().put("subsonic-response", new JSONObject()
                .put("status", "failed").put("error", new JSONObject().put("message", "fixture failure")))
                .toString();
        service.switchToGenreRadio(seed);
        service.next();
        service.switchToPureRandom();
        service.next();
        ReflectionHelpers.setField(service, "loading", true);

        requests.runNext();
        drainCallbacks();

        assertTrue(pending());
        assertTrue(loading());
        assertSame(seed, service.current());
        assertEquals(0, player.playCalls + player.pauseCalls);
        assertTrue(errors.isEmpty());
    }

    @Test public void replacingClientCancelsItsPendingRequestAndDiscardsItsResult() throws Exception {
        setLibrary(List.of(seed, song("folk", "Folk")));
        service.switchToGenreRadio(seed);
        service.next();
        service.setClient(new SubsonicClient(new ServerConfig("http://unused.invalid", "test", "test", false)));

        requests.runNext();
        drainCallbacks();

        assertSame(seed, service.current());
        assertFalse(pending());
        assertEquals(0, player.playCalls + player.pauseCalls);
        assertTrue(errors.isEmpty());
    }

    @Test public void obsoleteSequentialLibraryCannotOverwriteANewerQueue() throws Exception {
        setLibrary(List.of(song("old-library", "Folk")));
        ReflectionHelpers.setField(service, "currentSong", song("outside-queue", "Folk"));
        service.switchToSequential();
        assertEquals(1, requests.size());

        Song chosen = song("new-queue", "Rock");
        setCurrentAndQueue(chosen);
        service.switchToPureRandom();
        service.switchToSequential();
        requests.runNext();
        drainCallbacks();

        assertSame(chosen, service.current());
        List<Song> queue = ReflectionHelpers.getField(service, "sequenceQueue");
        assertEquals(List.of(chosen), queue);
        assertEquals(0, (int) ReflectionHelpers.getField(service, "sequenceIndex"));
    }

    @Test public void inFlightResponseAfterServiceDestructionCannotRestartPlayback() throws Exception {
        setLibrary(List.of(song("folk", "Folk")));
        service.switchToGenreRadio(seed);
        service.next();
        Runnable inFlight = requests.takeNext();
        controller.destroy();
        controller = null;

        inFlight.run();
        drainCallbacks();

        assertSame(seed, service.current());
        assertFalse(pending());
        assertEquals(0, player.playCalls);
        assertEquals(1, player.releaseCalls);
        assertTrue(errors.isEmpty());
    }

    @Test public void allRandomModesReturnToSelectedSongsAndThenReplayForwardBeforeDrawingAgain() throws Exception {
        setLibrary(List.of(seed, song("folk-a", "Folk"), song("folk-b", "Folk"), song("folk-c", "Folk")));
        for (int mode = 0; mode < 3; mode++) {
            beginRandomMode(mode);
            service.next();
            completeSelectionWithoutOpeningStream();
            Song first = service.current();
            service.next();
            completeSelectionWithoutOpeningStream();
            Song second = service.current();
            assertNotEquals(first.id, second.id);
            int calls = libraryRequests.get() + randomRequests.get();

            navigateWithoutOpeningStream(service::previous);
            assertSame(first, service.current());
            navigateWithoutOpeningStream(service::previous);
            assertSame(seed, service.current());
            navigateWithoutOpeningStream(service::previous);
            assertSame("The oldest entry must not draw another random song", seed, service.current());
            navigateWithoutOpeningStream(service::next);
            assertSame(first, service.current());
            navigateWithoutOpeningStream(service::next);
            assertSame(second, service.current());
            assertEquals(calls, libraryRequests.get() + randomRequests.get());
            assertEquals(0, requests.size());

            service.next();
            assertEquals("Only the end of history should request another selection", 1, requests.size());
            completeSelectionWithoutOpeningStream();
            assertNotEquals(second.id, service.current().id);
            assertTrue(errors.isEmpty());
        }
    }

    @Test public void previousDuringPendingSelectionCancelsItAndKeepsTheForwardSong() throws Exception {
        setLibrary(List.of(seed, song("folk-a", "Folk"), song("folk-b", "Folk")));
        beginRandomMode(2);
        service.next();
        completeSelectionWithoutOpeningStream();
        Song selected = service.current();
        service.next();
        assertTrue(pending());

        navigateWithoutOpeningStream(service::previous);
        assertSame(seed, service.current());
        requests.runNext();
        drainCallbacks();
        assertSame(seed, service.current());
        assertFalse(pending());

        navigateWithoutOpeningStream(service::next);
        assertSame(selected, service.current());
        assertEquals(0, requests.size());
    }

    @Test public void previousAlsoRejectsASelectionAlreadyQueuedOnTheMainThread() throws Exception {
        setLibrary(List.of(seed, song("folk-a", "Folk"), song("folk-b", "Folk")));
        beginRandomMode(2);
        service.next();
        completeSelectionWithoutOpeningStream();
        Song selected = service.current();
        service.next();
        requests.runNext();

        navigateWithoutOpeningStream(service::previous);
        drainCallbacks();
        assertSame(seed, service.current());
        navigateWithoutOpeningStream(service::next);
        assertSame(selected, service.current());
    }

    @Test public void changingRandomStrategyRetainsPastButUsesNewStrategyForTheNextSelection() throws Exception {
        setLibrary(List.of(seed, song("folk-a", "Folk"), song("folk-b", "Folk")));
        beginRandomMode(2);
        service.next();
        completeSelectionWithoutOpeningStream();
        Song first = service.current();
        service.next();
        completeSelectionWithoutOpeningStream();
        navigateWithoutOpeningStream(service::previous);
        service.switchToRadio(2018, 2022, null);

        navigateWithoutOpeningStream(service::previous);
        assertSame(seed, service.current());
        navigateWithoutOpeningStream(service::next);
        assertSame(first, service.current());
        service.next();
        assertEquals("Old forward entries must not override a newly chosen strategy", 1, requests.size());
        completeSelectionWithoutOpeningStream();
    }

    private void beginRandomMode(int mode) {
        setCurrentAndQueue(seed);
        service.switchToSequential();
        if (mode == 0) service.switchToPureRandom();
        else if (mode == 1) service.switchToRadio(2018, 2022, null);
        else service.switchToGenreRadio(seed);
    }

    private void navigateWithoutOpeningStream(Runnable navigation) {
        ReflectionHelpers.setField(service, "client", null);
        navigation.run();
        ReflectionHelpers.setField(service, "client", client);
    }

    private void completeSelectionWithoutOpeningStream() {
        // The worker must use its captured client, while prepareCurrent's ordinary null-client
        // guard prevents creating an ExoPlayer stream. Selection and all callbacks stay real.
        ReflectionHelpers.setField(service, "client", null);
        requests.runNext();
        drainCallbacks();
        ReflectionHelpers.setField(service, "client", client);
    }

    private void drainCallbacks() { shadowOf(Looper.getMainLooper()).idle(); }
    private boolean pending() { return ReflectionHelpers.getField(service, "radioRequestPending"); }
    private boolean loading() { return ReflectionHelpers.getField(service, "loading"); }

    private void setLibrary(List<Song> songs) throws Exception {
        JSONArray values = new JSONArray();
        for (Song song : songs) values.put(song.toJson());
        response = new JSONObject().put("subsonic-response", new JSONObject().put("status", "ok")
                .put("searchResult3", new JSONObject().put("song", values))
                .put("randomSongs", new JSONObject().put("song", values))).toString();
    }

    private void setCurrentAndQueue(Song... songs) {
        List<Song> queue = ReflectionHelpers.getField(service, "sequenceQueue");
        queue.clear();
        queue.addAll(List.of(songs));
        ReflectionHelpers.setField(service, "sequenceIndex", 0);
        ReflectionHelpers.setField(service, "currentSong", songs[0]);
        long revision = ReflectionHelpers.getField(service, "sequenceQueueRevision");
        ReflectionHelpers.setField(service, "sequenceQueueRevision", revision + 1);
    }

    private static Song song(String id, String genre) {
        return new Song(id, id + " title", "artist", "album", "", genre,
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
        int pauseCalls;
        int playCalls;
        int releaseCalls;

        @Override public Object invoke(Object proxy, Method method, Object[] args) {
            return switch (method.getName()) {
                case "isPlaying" -> playing;
                case "getPlayWhenReady" -> playWhenReady;
                case "getPlaybackState" -> Player.STATE_READY;
                case "getCurrentPosition" -> 12_000L;
                case "getDuration" -> 180_000L;
                case "pause" -> { pauseCalls++; playing = false; playWhenReady = false; yield null; }
                case "play" -> { playCalls++; playing = true; playWhenReady = true; yield null; }
                case "release" -> { releaseCalls++; yield null; }
                case "toString" -> "GenreRadioFakeExoPlayer";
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
