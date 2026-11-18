package com.yearring.music;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import android.app.PendingIntent;
import android.content.ComponentName;
import android.media.AudioAttributes;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Build;

import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.common.Player;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutorService;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.annotation.LooperMode;
import org.robolectric.annotation.RealObject;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowMediaSession;
import org.robolectric.util.ReflectionHelpers;
import org.robolectric.util.ReflectionHelpers.ClassParameter;

/** Tests the actual service and its wired transport callbacks without opening a network stream. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = {28, 35}, shadows = PlaybackServiceMediaSessionTest.RecordingMediaSession.class)
@LooperMode(LooperMode.Mode.PAUSED)
public class PlaybackServiceMediaSessionTest {
    private static final long EXPECTED_ACTIONS = PlaybackState.ACTION_PLAY
            | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE
            | PlaybackState.ACTION_SKIP_TO_NEXT | PlaybackState.ACTION_SKIP_TO_PREVIOUS
            | PlaybackState.ACTION_FAST_FORWARD | PlaybackState.ACTION_REWIND
            | PlaybackState.ACTION_STOP | PlaybackState.ACTION_SEEK_TO
            | PlaybackState.ACTION_SKIP_TO_QUEUE_ITEM;

    private ServiceController<PlaybackService> controller;
    private PlaybackService service;
    private MediaSession session;
    private PlaybackMediaSessionCallback callback;

    @Before
    public void setUp() {
        MediaDiagnostics.clear();
        controller = Robolectric.buildService(PlaybackService.class).create();
        service = controller.get();
        session = ReflectionHelpers.getField(service, "mediaSession");
        callback = ReflectionHelpers.getField(service, "mediaSessionCallback");
    }

    @After
    public void tearDown() {
        if (controller != null) controller.destroy();
        MediaDiagnostics.clear();
    }

    @Test
    public void creationRegistersLocalMusicSessionWithoutTakingButtonsBeforeSongSelection() {
        RecordingMediaSession recording = Shadow.extract(session);
        assertEquals(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS
                | MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS, recording.flags);
        assertNotNull(recording.localAudioAttributes);
        assertEquals(AudioAttributes.USAGE_MEDIA, recording.localAudioAttributes.getUsage());
        assertEquals(AudioAttributes.CONTENT_TYPE_MUSIC,
                recording.localAudioAttributes.getContentType());
        assertFalse(session.isActive());
        assertEquals(PlaybackState.STATE_NONE, publishedState().getState());
        assertEquals(MediaSession.QueueItem.UNKNOWN_ID, publishedState().getActiveQueueItemId());
        assertEquals(0L, publishedState().getActions() & PlaybackState.ACTION_SKIP_TO_QUEUE_ITEM);
        assertTrue(recording.queue.isEmpty());
        assertSame(session, ReflectionHelpers.getStaticField(MediaButtonReceiver.class, "activeSession"));
        if (Build.VERSION.SDK_INT >= 31) {
            assertEquals(new ComponentName(service, MediaButtonReceiver.class), recording.receiver);
        } else {
            assertNotNull(recording.receiverIntent);
        }
    }

    @Test
    public void playbackChangesPublishAllTransportActionsStatePositionAndSpeed() {
        selectQueue(1);
        FakePlayer player = installPlayer();
        player.playing = true;
        player.playWhenReady = true;
        player.position = 12_345L;
        ReflectionHelpers.setField(service, "playbackSpeed", 1.25f);

        notifyPlayback();

        assertTrue(session.isActive());
        assertEquals(EXPECTED_ACTIONS, publishedState().getActions());
        assertEquals(PlaybackState.STATE_PLAYING, publishedState().getState());
        assertEquals(12_345L, publishedState().getPosition());
        assertEquals(1.25f, publishedState().getPlaybackSpeed(), 0f);

        player.playing = false;
        ReflectionHelpers.setField(service, "loading", true);
        notifyPlayback();
        assertEquals(PlaybackState.STATE_BUFFERING, publishedState().getState());
        assertTrue(session.isActive());

        ReflectionHelpers.setField(service, "loading", false);
        notifyPlayback();
        assertEquals(PlaybackState.STATE_PAUSED, publishedState().getState());
        assertEquals(0f, publishedState().getPlaybackSpeed(), 0f);
        assertTrue("Paused playback must remain controllable by the car", session.isActive());
    }

    @Test
    public void publishedQueueMetadataAndActiveItemDescribeTheSameCurrentTrack() {
        List<Song> songs = selectQueue(1);
        notifyPlayback();

        RecordingMediaSession recording = Shadow.extract(session);
        assertEquals(3, recording.queue.size());
        for (int index = 0; index < songs.size(); index++) {
            assertEquals(songs.get(index).id,
                    recording.queue.get(index).getDescription().getMediaId());
            assertEquals(songs.get(index).title,
                    recording.queue.get(index).getDescription().getTitle());
        }
        MediaSession.QueueItem active = recording.queue.get(1);
        assertEquals(active.getQueueId(), publishedState().getActiveQueueItemId());
        assertNotNull(recording.metadata);
        assertEquals(active.getDescription().getMediaId(),
                recording.metadata.getString(MediaMetadata.METADATA_KEY_MEDIA_ID));
        assertEquals(songs.get(1).title,
                recording.metadata.getString(MediaMetadata.METADATA_KEY_TITLE));
        assertEquals(2L, recording.metadata.getLong(MediaMetadata.METADATA_KEY_TRACK_NUMBER));
        assertEquals(3L, recording.metadata.getLong(MediaMetadata.METADATA_KEY_NUM_TRACKS));
    }

    @Test
    public void queueCallbackSelectsTheTrackMappedToThePublishedId() {
        List<Song> songs = selectQueue(0);
        notifyPlayback();
        RecordingMediaSession recording = Shadow.extract(session);
        long thirdItemId = recording.queue.get(2).getQueueId();

        callback.onSkipToQueueItem(thirdItemId);

        assertSame(songs.get(2), service.current());
        assertEquals(2, (int) ReflectionHelpers.getField(service, "sequenceIndex"));
        // As in other navigation tests, a null client stops prepareCurrent before network I/O.
        // Explicitly publish the resulting selection to inspect its queue/metadata relationship.
        notifyPlayback();
        assertEquals(thirdItemId, publishedState().getActiveQueueItemId());
        assertEquals(songs.get(2).id,
                recording.metadata.getString(MediaMetadata.METADATA_KEY_MEDIA_ID));
    }

    @Test
    public void unknownAndExpiredQueueIdsDoNotChangeTrackOrPlayback() {
        selectQueue(0);
        notifyPlayback();
        RecordingMediaSession recording = Shadow.extract(session);
        long expiredId = recording.queue.get(1).getQueueId();
        List<Song> replacement = selectQueue(0);
        FakePlayer player = installPlayer();
        player.playing = true;
        player.playWhenReady = true;
        player.position = 12_345L;
        notifyPlayback();
        long activeId = publishedState().getActiveQueueItemId();
        int generation = ReflectionHelpers.getField(service, "radioGeneration");

        callback.onSkipToQueueItem(expiredId);
        callback.onSkipToQueueItem(Long.MAX_VALUE);
        callback.onSkipToQueueItem(MediaSession.QueueItem.UNKNOWN_ID);

        assertSame(replacement.get(0), service.current());
        assertEquals(0, (int) ReflectionHelpers.getField(service, "sequenceIndex"));
        assertEquals(generation, (int) ReflectionHelpers.getField(service, "radioGeneration"));
        assertEquals(activeId, publishedState().getActiveQueueItemId());
        assertEquals(12_345L, player.position);
        assertTrue(player.playing);
        assertTrue(player.playWhenReady);
        assertEquals(0, player.pauseCalls + player.playCalls + player.seekCalls + player.releaseCalls);
    }

    @Test
    public void randomModePublishesCurrentItemWithoutAdvertisingQueueSelection() {
        List<Song> songs = selectQueue(1);
        notifyPlayback();
        RecordingMediaSession recording = Shadow.extract(session);
        long sequentialId = recording.queue.get(2).getQueueId();

        service.switchToPureRandom();

        assertEquals(1, recording.queue.size());
        assertEquals(recording.queue.get(0).getQueueId(), publishedState().getActiveQueueItemId());
        assertEquals(songs.get(1).id, recording.queue.get(0).getDescription().getMediaId());
        assertEquals(0L, publishedState().getActions() & PlaybackState.ACTION_SKIP_TO_QUEUE_ITEM);
        callback.onSkipToQueueItem(sequentialId);
        callback.onSkipToQueueItem(recording.queue.get(0).getQueueId());
        assertSame(songs.get(1), service.current());
    }

    @Test
    public void diagnosticsDoNotExposeMediaOrCredentialsAndDoNotMutatePlayback() {
        List<Song> songs = selectQueue(1);
        service.setClient(new SubsonicClient(new ServerConfig("https://private-host.invalid",
                "private-user-marker", "private-secret-marker", false)));
        ReflectionHelpers.setField(service, "streamOverrideUrl", "https://private-radio.invalid/token-marker");
        FakePlayer player = installPlayer();
        player.playing = true;
        player.playWhenReady = true;
        player.position = 12_345L;
        notifyPlayback();
        PlaybackState beforeState = publishedState();
        MediaQueueProjection.Snapshot beforeQueue = ReflectionHelpers.getField(service, "publishedQueue");

        String report = service.getMediaDiagnostics();
        service.getMediaDiagnostics();

        for (String privateValue : new String[] {songs.get(1).title, "private-host.invalid",
                "private-user-marker", "private-secret-marker", "private-radio.invalid", "token-marker"}) {
            assertFalse("Report exposed " + privateValue, report.contains(privateValue));
        }
        assertTrue(report.contains("clientConfigured=true"));
        assertTrue(report.contains("playWhenReady=true"));
        assertSame(songs.get(1), service.current());
        assertSame(beforeState, publishedState());
        assertSame(beforeQueue, ReflectionHelpers.getField(service, "publishedQueue"));
        assertEquals(12_345L, player.position);
        assertTrue(player.playing);
        assertTrue(player.playWhenReady);
        assertEquals(0, player.pauseCalls + player.playCalls + player.seekCalls + player.releaseCalls);
    }

    @Test
    public void pauseCallbackCancelsPlayWhenReadyEvenWhenPlayerIsNotYetPlaying() {
        selectQueue(1);
        FakePlayer player = installPlayer();
        player.playWhenReady = true;
        player.playing = false;

        callback.onPause();

        assertEquals(1, player.pauseCalls);
        assertFalse(player.playWhenReady);
        assertEquals(PlaybackState.STATE_PAUSED, publishedState().getState());
        assertTrue(session.isActive());
    }

    @Test
    public void toggleAlsoPausesPendingPlaybackInsteadOfStartingItAgain() {
        selectQueue(1);
        FakePlayer player = installPlayer();
        player.playWhenReady = true;
        player.playing = false;

        service.toggle();

        assertEquals(1, player.pauseCalls);
        assertEquals(0, player.playCalls);
        assertFalse(player.playWhenReady);
    }

    @Test
    public void previousAfterFiveSecondsSelectsPreviousTrackAndWrapsAtStart() {
        List<Song> songs = selectQueue(1);
        FakePlayer player = installPlayer();
        player.position = 8_000L;

        callback.onSkipToPrevious();

        assertSame(songs.get(0), service.current());
        assertEquals(0, (int) ReflectionHelpers.getField(service, "sequenceIndex"));
        assertEquals("Previous must change tracks instead of seeking to the beginning", 0, player.seekCalls);
        callback.onSkipToPrevious();
        assertSame(songs.get(2), service.current());
        callback.onSkipToNext();
        assertSame(songs.get(0), service.current());
    }

    @Test
    public void carPreviousAndRewindNavigateRandomHistoryAndNextReplaysItForward() {
        List<Song> songs = selectQueue(0);
        service.switchToPureRandom();
        ReflectionHelpers.setField(service, "currentSong", songs.get(1));
        ReflectionHelpers.callInstanceMethod(service, "prepareCurrent");
        ReflectionHelpers.setField(service, "currentSong", songs.get(2));
        ReflectionHelpers.callInstanceMethod(service, "prepareCurrent");
        FakePlayer player = installPlayer();
        player.position = 8_000L;

        callback.onSkipToPrevious();
        assertSame(songs.get(1), service.current());
        callback.onRewind();
        assertSame(songs.get(0), service.current());
        callback.onFastForward();
        assertSame(songs.get(1), service.current());
        callback.onSkipToNext();
        assertSame(songs.get(2), service.current());
        assertEquals("History navigation must change songs, not seek the old player", 0, player.seekCalls);
    }

    @Test
    public void seekCallbackImmediatelyPublishesNewPositionAndClampsOutOfRangeValues() {
        selectQueue(1);
        FakePlayer player = installPlayer();
        player.playing = true;
        player.playWhenReady = true;
        notifyPlayback();

        callback.onSeekTo(45_678L);

        assertEquals(45_678L, player.position);
        assertEquals(45_678L, publishedState().getPosition());
        assertEquals(PlaybackState.STATE_PLAYING, publishedState().getState());
        callback.onSeekTo(-1L);
        assertEquals(0L, publishedState().getPosition());
        callback.onSeekTo(Long.MAX_VALUE);
        assertEquals(Integer.MAX_VALUE, publishedState().getPosition());
    }

    @Test
    public void destructionDetachesReceiverDeactivatesSessionAndReleasesResources() {
        selectQueue(1);
        FakePlayer player = installPlayer();
        notifyPlayback();
        assertTrue(session.isActive());

        controller.destroy();
        controller = null;

        assertNull(ReflectionHelpers.getStaticField(MediaButtonReceiver.class, "activeSession"));
        assertFalse(session.isActive());
        assertEquals(1, player.releaseCalls);
        assertNull(ReflectionHelpers.getField(service, "player"));
        assertTrue(((ExecutorService) ReflectionHelpers.getField(service, "radioExecutor")).isShutdown());
        assertTrue(((ExecutorService) ReflectionHelpers.getField(service, "lyricsExecutor")).isShutdown());
    }

    private List<Song> selectQueue(int index) {
        List<Song> songs = Arrays.asList(song("first"), song("second"), song("third"));
        List<Song> queue = ReflectionHelpers.getField(service, "sequenceQueue");
        queue.clear();
        queue.addAll(songs);
        long revision = ReflectionHelpers.getField(service, "sequenceQueueRevision");
        ReflectionHelpers.setField(service, "sequenceQueueRevision", revision + 1L);
        ReflectionHelpers.setField(service, "sequenceIndex", index);
        ReflectionHelpers.setField(service, "currentSong", songs.get(index));
        // Keep client null so track navigation exercises the real queue logic without network I/O.
        return songs;
    }

    private static Song song(String id) {
        return new Song(id, id + " title", "artist", "album", "", "", 2026, 180,
                false, "mp3", "audio/mpeg", "");
    }

    private FakePlayer installPlayer() {
        FakePlayer player = new FakePlayer();
        ExoPlayer proxy = (ExoPlayer) Proxy.newProxyInstance(ExoPlayer.class.getClassLoader(),
                new Class<?>[] {ExoPlayer.class}, player);
        ReflectionHelpers.setField(service, "player", proxy);
        return player;
    }

    private void notifyPlayback() {
        ReflectionHelpers.callInstanceMethod(service, "notifyPlayback");
    }

    private PlaybackState publishedState() {
        // Robolectric 4.14.1's controller shadow does not mirror session writes. Inspect Android's
        // actual state stored by setPlaybackState; do not populate a controller shadow in the test.
        return ReflectionHelpers.getField(session, "mPlaybackState");
    }

    private static final class FakePlayer implements InvocationHandler {
        boolean playing;
        boolean playWhenReady;
        long position;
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
                case "toString" -> "FakeExoPlayer";
                case "hashCode" -> System.identityHashCode(proxy);
                case "equals" -> proxy == args[0];
                default -> throw new AssertionError("Unexpected player call: " + method);
            };
        }
    }

    /** Records platform-bound registration arguments and still executes the Android methods. */
    @Implements(MediaSession.class)
    public static class RecordingMediaSession extends ShadowMediaSession {
        @RealObject private MediaSession realSession;
        int flags;
        AudioAttributes localAudioAttributes;
        ComponentName receiver;
        PendingIntent receiverIntent;
        List<MediaSession.QueueItem> queue;
        MediaMetadata metadata;

        @Implementation
        protected void setQueue(List<MediaSession.QueueItem> value) {
            queue = value == null ? null : new ArrayList<>(value);
            Shadow.directlyOn(realSession, MediaSession.class, "setQueue",
                    ClassParameter.from(List.class, value));
        }

        @Implementation
        protected void setMetadata(MediaMetadata value) {
            metadata = value;
            Shadow.directlyOn(realSession, MediaSession.class, "setMetadata",
                    ClassParameter.from(MediaMetadata.class, value));
        }

        @Implementation
        protected void setFlags(int value) {
            flags = value;
            Shadow.directlyOn(realSession, MediaSession.class, "setFlags", ClassParameter.from(int.class, value));
        }

        @Implementation
        protected void setPlaybackToLocal(AudioAttributes value) {
            localAudioAttributes = value;
            Shadow.directlyOn(realSession, MediaSession.class, "setPlaybackToLocal",
                    ClassParameter.from(AudioAttributes.class, value));
        }

        @Implementation(minSdk = 31)
        protected void setMediaButtonBroadcastReceiver(ComponentName value) {
            receiver = value;
            Shadow.directlyOn(realSession, MediaSession.class, "setMediaButtonBroadcastReceiver",
                    ClassParameter.from(ComponentName.class, value));
        }

        @Implementation
        protected void setMediaButtonReceiver(PendingIntent value) {
            receiverIntent = value;
            Shadow.directlyOn(realSession, MediaSession.class, "setMediaButtonReceiver",
                    ClassParameter.from(PendingIntent.class, value));
        }
    }
}
