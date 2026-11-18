package com.yearring.music;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.content.Intent;
import android.media.session.MediaSession;
import android.media.session.MediaSessionManager.RemoteUserInfo;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.Looper;
import android.view.KeyEvent;
import android.view.ViewConfiguration;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import org.robolectric.util.ReflectionHelpers;

/** Regression coverage for AVRCP commands delivered as transport calls or media keys. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = {28, 35}, manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
public class PlaybackMediaSessionCallbackTest {
    private static final long ALL_ACTIONS = PlaybackState.ACTION_PLAY
            | PlaybackState.ACTION_PAUSE
            | PlaybackState.ACTION_STOP
            | PlaybackState.ACTION_PLAY_PAUSE
            | PlaybackState.ACTION_SKIP_TO_NEXT
            | PlaybackState.ACTION_SKIP_TO_PREVIOUS
            | PlaybackState.ACTION_FAST_FORWARD
            | PlaybackState.ACTION_REWIND
            | PlaybackState.ACTION_SEEK_TO
            | PlaybackState.ACTION_SKIP_TO_QUEUE_ITEM;

    private static final int[] TOGGLE_KEYS = {
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK
    };

    private static final int[] HANDLED_KEYS = {
            KeyEvent.KEYCODE_MEDIA_NEXT,
            KeyEvent.KEYCODE_MEDIA_PREVIOUS,
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,
            KeyEvent.KEYCODE_MEDIA_REWIND,
            KeyEvent.KEYCODE_MEDIA_PLAY,
            KeyEvent.KEYCODE_MEDIA_PAUSE,
            KeyEvent.KEYCODE_MEDIA_STOP,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            KeyEvent.KEYCODE_HEADSETHOOK
    };

    private static final String[] EXPECTED_COMMANDS = {
            "next", "previous", "next", "previous", "play", "pause", "stop", "pause", "pause"
    };

    private FakeControls controls;
    private PlaybackMediaSessionCallback callback;
    private MediaSession session;

    @Before
    public void setUp() {
        MediaDiagnostics.clear();
        controls = new FakeControls();
        callback = new PlaybackMediaSessionCallback(controls);
        session = new MediaSession(RuntimeEnvironment.getApplication(), "GerbeeCallbackTest");
        session.setCallback(callback, new Handler(Looper.getMainLooper()));
        session.setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS
                | MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS);
        setPlaybackState(PlaybackState.STATE_PLAYING);
        session.setActive(true);
    }

    @After
    public void tearDown() {
        session.release();
        MediaDiagnostics.clear();
    }

    @Test
    public void transportCallbacksForwardAllCommandsInOrder() {
        callback.onPlay();
        callback.onPause();
        callback.onStop();
        callback.onSkipToNext();
        callback.onSkipToPrevious();
        callback.onFastForward();
        callback.onRewind();
        callback.onSeekTo(123456789L);

        assertEquals(Arrays.asList("play", "pause", "stop", "next", "previous", "next",
                "previous", "seek:123456789"), controls.events);
    }

    @Test
    public void seekPreservesLongPositionWithoutTruncation() {
        long position = (long) Integer.MAX_VALUE + 12345L;

        callback.onSeekTo(position);
        callback.onSeekTo(0L);

        assertEquals(Arrays.asList("seek:" + position, "seek:0"), controls.events);
    }

    @Test
    public void queueSelectionPreservesLongIdWithoutTruncation() {
        long id = (long) Integer.MAX_VALUE + 12345L;

        callback.onSkipToQueueItem(id);
        callback.onSkipToQueueItem(Long.MAX_VALUE);
        callback.onSkipToQueueItem(MediaSession.QueueItem.UNKNOWN_ID);

        assertEquals(Arrays.asList("queue:" + id, "queue:" + Long.MAX_VALUE,
                "queue:" + MediaSession.QueueItem.UNKNOWN_ID), controls.events);
        assertTrue(MediaDiagnostics.report().contains("commandCount=3"));
    }

    @Test
    public void diagnosticsObserveUnsupportedAndRepeatedKeysWithoutChangingDispatch() {
        controls.controller = "com.android.bluetooth";
        assertFalse(dispatchMediaButton(mediaKey(10001, KeyEvent.ACTION_DOWN, 0)));
        assertTrue(dispatchMediaButton(mediaKey(KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.ACTION_DOWN, 0)));
        assertTrue(dispatchMediaButton(mediaKey(KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.ACTION_DOWN, 1)));
        assertTrue(dispatchMediaButton(mediaKey(KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.ACTION_UP, 0)));

        assertEquals(Arrays.asList("next"), controls.events);
        String report = MediaDiagnostics.report();
        assertTrue(report.contains("keyEventCount=4 commandCount=1"));
        assertTrue(report.contains("keyCode=10001"));
        assertTrue(report.contains("action=ACTION_UP"));
        assertTrue(report.contains("repeat=1"));
        assertTrue(report.contains("controller=com.android.bluetooth"));
    }

    @Test
    public void fastForwardAndRewindAreLoggedOnceAndStillSelectAdjacentTracks() {
        callback.onFastForward();
        callback.onRewind();

        assertEquals(Arrays.asList("next", "previous"), controls.events);
        String report = MediaDiagnostics.report();
        assertTrue(report.contains("keyEventCount=0 commandCount=2"));
        assertTrue(report.contains("name=fast_forward"));
        assertTrue(report.contains("name=rewind"));
    }

    @Test
    public void initialKeyDownDispatchesEachSupportedCommandExactlyOnce() {
        for (int index = 0; index < HANDLED_KEYS.length; index++) {
            controls.events.clear();
            String key = KeyEvent.keyCodeToString(HANDLED_KEYS[index]);

            assertTrue(key, dispatchMediaButton(mediaKey(
                    HANDLED_KEYS[index], KeyEvent.ACTION_DOWN, 0)));
            finishSingleTapWindow();

            assertEquals(key, Arrays.asList(EXPECTED_COMMANDS[index]), controls.events);
        }
    }

    @Test
    public void keyUpIsConsumedWithoutDispatchingAnotherCommand() {
        for (int keyCode : HANDLED_KEYS) {
            assertTrue(KeyEvent.keyCodeToString(keyCode), dispatchMediaButton(
                    mediaKey(keyCode, KeyEvent.ACTION_UP, 0)));
        }

        finishSingleTapWindow();
        assertTrue(controls.events.isEmpty());
    }

    @Test
    public void repeatedKeyDownIsConsumedWithoutDispatching() {
        for (int keyCode : HANDLED_KEYS) {
            for (int repeatCount : new int[] {1, 2, 20}) {
                assertTrue(KeyEvent.keyCodeToString(keyCode), dispatchMediaButton(
                        mediaKey(keyCode, KeyEvent.ACTION_DOWN, repeatCount)));
            }
        }

        finishSingleTapWindow();
        assertTrue(controls.events.isEmpty());
    }

    @Test
    public void completeLongPressDispatchesEachCommandOnlyOnce() {
        for (int index = 0; index < HANDLED_KEYS.length; index++) {
            controls.events.clear();
            int keyCode = HANDLED_KEYS[index];

            assertTrue(dispatchMediaButton(mediaKey(keyCode, KeyEvent.ACTION_DOWN, 0)));
            assertTrue(dispatchMediaButton(mediaKey(keyCode, KeyEvent.ACTION_DOWN, 1)));
            assertTrue(dispatchMediaButton(mediaKey(keyCode, KeyEvent.ACTION_DOWN, 2)));
            assertTrue(dispatchMediaButton(mediaKey(keyCode, KeyEvent.ACTION_UP, 0)));

            assertEquals(KeyEvent.keyCodeToString(keyCode),
                    Arrays.asList(EXPECTED_COMMANDS[index]), controls.events);
            finishSingleTapWindow();
            assertEquals("No delayed action after a long press: " + KeyEvent.keyCodeToString(keyCode),
                    Arrays.asList(EXPECTED_COMMANDS[index]), controls.events);
        }
    }

    @Test
    public void rapidIndependentNextPressesBothAdvance() {
        assertTrue(dispatchMediaButton(
                mediaKey(KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.ACTION_DOWN, 0)));
        assertTrue(dispatchMediaButton(
                mediaKey(KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.ACTION_DOWN, 0)));

        assertEquals(Arrays.asList("next", "next"), controls.events);
    }

    @Test
    public void rapidIndependentPreviousPressesBothGoBack() {
        assertTrue(dispatchMediaButton(
                mediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.ACTION_DOWN, 0)));
        assertTrue(dispatchMediaButton(
                mediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.ACTION_DOWN, 0)));

        assertEquals(Arrays.asList("previous", "previous"), controls.events);
    }

    @Test
    public void singleToggleTapPausesPlayingSessionAfterDoubleTapWindow() {
        for (int keyCode : TOGGLE_KEYS) {
            controls.events.clear();

            pressAndRelease(keyCode);

            assertTrue("A single tap remains pending for double-tap detection", controls.events.isEmpty());
            finishSingleTapWindow();
            assertEquals(KeyEvent.keyCodeToString(keyCode), Arrays.asList("pause"), controls.events);
        }
    }

    @Test
    public void singleToggleTapPlaysPausedSessionAfterDoubleTapWindow() {
        setPlaybackState(PlaybackState.STATE_PAUSED);
        for (int keyCode : TOGGLE_KEYS) {
            controls.events.clear();

            pressAndRelease(keyCode);

            assertTrue(controls.events.isEmpty());
            finishSingleTapWindow();
            assertEquals(KeyEvent.keyCodeToString(keyCode), Arrays.asList("play"), controls.events);
        }
    }

    @Test
    public void rapidDoubleTapOfEitherToggleKeySkipsOnceWithoutPause() {
        for (int keyCode : TOGGLE_KEYS) {
            controls.events.clear();

            pressAndRelease(keyCode);
            pressAndRelease(keyCode);

            assertEquals(KeyEvent.keyCodeToString(keyCode), Arrays.asList("next"), controls.events);
            finishSingleTapWindow();
            assertEquals("No delayed toggle after double tap: " + KeyEvent.keyCodeToString(keyCode),
                    Arrays.asList("next"), controls.events);
        }
    }

    @Test
    public void toggleTapsSeparatedByDoubleTapWindowRemainIndependent() {
        for (int keyCode : TOGGLE_KEYS) {
            controls.events.clear();
            setPlaybackState(PlaybackState.STATE_PLAYING);

            pressAndRelease(keyCode);
            finishSingleTapWindow();
            assertEquals(Arrays.asList("pause"), controls.events);

            setPlaybackState(PlaybackState.STATE_PAUSED);
            pressAndRelease(keyCode);
            finishSingleTapWindow();

            assertEquals(KeyEvent.keyCodeToString(keyCode),
                    Arrays.asList("pause", "play"), controls.events);
        }
    }

    @Test
    public void nextDuringPendingSingleTapImmediatelyResolvesTapBeforeSkipping() {
        for (int keyCode : TOGGLE_KEYS) {
            controls.events.clear();

            pressAndRelease(keyCode);
            assertTrue(controls.events.isEmpty());
            pressAndRelease(KeyEvent.KEYCODE_MEDIA_NEXT);

            assertEquals(KeyEvent.keyCodeToString(keyCode),
                    Arrays.asList("pause", "next"), controls.events);
            finishSingleTapWindow();
            assertEquals("No stale delayed pause after next: " + KeyEvent.keyCodeToString(keyCode),
                    Arrays.asList("pause", "next"), controls.events);
        }
    }

    @Test
    public void fastForwardDuringPendingSingleTapResolvesTapBeforeSkipping() {
        for (int keyCode : TOGGLE_KEYS) {
            controls.events.clear();

            pressAndRelease(keyCode);
            pressAndRelease(KeyEvent.KEYCODE_MEDIA_FAST_FORWARD);

            assertEquals(KeyEvent.keyCodeToString(keyCode),
                    Arrays.asList("pause", "next"), controls.events);
            finishSingleTapWindow();
            assertEquals(Arrays.asList("pause", "next"), controls.events);
        }
    }

    @Test
    public void nextAfterResolvedSingleTapDoesNotTriggerAnotherPause() {
        for (int keyCode : TOGGLE_KEYS) {
            controls.events.clear();

            pressAndRelease(keyCode);
            finishSingleTapWindow();
            pressAndRelease(KeyEvent.KEYCODE_MEDIA_NEXT);

            assertEquals(KeyEvent.keyCodeToString(keyCode),
                    Arrays.asList("pause", "next"), controls.events);
            finishSingleTapWindow();
            assertEquals(Arrays.asList("pause", "next"), controls.events);
        }
    }

    @Test
    public void unrelatedKeysAreNotConsumedOrDispatched() {
        for (int keyCode : new int[] {
                KeyEvent.KEYCODE_UNKNOWN, KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_A}) {
            assertFalse(dispatchMediaButton(mediaKey(keyCode, KeyEvent.ACTION_DOWN, 0)));
            assertFalse(dispatchMediaButton(mediaKey(keyCode, KeyEvent.ACTION_DOWN, 1)));
            assertFalse(dispatchMediaButton(mediaKey(keyCode, KeyEvent.ACTION_UP, 0)));
        }

        assertTrue(controls.events.isEmpty());
    }

    @Test
    public void nullOrMissingKeyEventIsNotConsumedOrDispatched() {
        assertFalse(dispatchMediaButton(null));
        assertFalse(dispatchMediaButton(new Intent(Intent.ACTION_MEDIA_BUTTON)));
        assertFalse(dispatchMediaButton(new Intent(Intent.ACTION_MEDIA_BUTTON)
                .putExtra(Intent.EXTRA_KEY_EVENT, (KeyEvent) null)));

        assertTrue(controls.events.isEmpty());
    }

    @Test
    public void unrelatedOrMissingIntentActionDoesNotDispatchMediaKey() {
        Intent wrongAction = mediaKey(KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.ACTION_DOWN, 0);
        wrongAction.setAction(Intent.ACTION_VIEW);
        Intent missingAction = mediaKey(KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.ACTION_DOWN, 0);
        missingAction.setAction(null);

        assertFalse(dispatchMediaButton(wrongAction));
        assertFalse(dispatchMediaButton(missingAction));

        assertTrue(controls.events.isEmpty());
    }

    private static Intent mediaKey(int keyCode, int action, int repeatCount) {
        KeyEvent event = new KeyEvent(100L, 100L + repeatCount, action, keyCode, repeatCount);
        return new Intent(Intent.ACTION_MEDIA_BUTTON).putExtra(Intent.EXTRA_KEY_EVENT, event);
    }

    private boolean dispatchMediaButton(Intent intent) {
        // Robolectric 4.14.1 does not route MediaController media keys through its
        // system-service binder. Recreate only the controller context installed
        // by MediaSession.CallbackMessageHandler around each real callback.
        // Android's callback implementation and delayed single/double-tap handler
        // still run unchanged; these tests do not exercise the Bluetooth/binder path.
        Object callbackHandler = ReflectionHelpers.getField(session, "mCallback");
        Object previousController = ReflectionHelpers.getField(
                callbackHandler, "mCurrentControllerInfo");
        ReflectionHelpers.setField(callbackHandler, "mCurrentControllerInfo",
                new RemoteUserInfo("com.android.bluetooth", 1234, 1002));
        try {
            return callback.onMediaButtonEvent(intent);
        } finally {
            ReflectionHelpers.setField(callbackHandler, "mCurrentControllerInfo",
                    previousController);
        }
    }

    private void setPlaybackState(int state) {
        session.setPlaybackState(new PlaybackState.Builder()
                .setActions(ALL_ACTIONS)
                .setState(state, 0L, state == PlaybackState.STATE_PLAYING ? 1.0f : 0.0f)
                .build());
    }

    private void pressAndRelease(int keyCode) {
        assertTrue(dispatchMediaButton(mediaKey(keyCode, KeyEvent.ACTION_DOWN, 0)));
        assertTrue(dispatchMediaButton(mediaKey(keyCode, KeyEvent.ACTION_UP, 0)));
    }

    private static void finishSingleTapWindow() {
        shadowOf(Looper.getMainLooper()).idleFor(
                Duration.ofMillis(ViewConfiguration.getDoubleTapTimeout() + 1L));
    }

    private static final class FakeControls implements PlaybackMediaSessionCallback.Controls {
        final List<String> events = new ArrayList<>();
        String controller = "unknown";

        @Override public void play() { events.add("play"); }
        @Override public void pause() { events.add("pause"); }
        @Override public void stop() { events.add("stop"); }
        @Override public void next() { events.add("next"); }
        @Override public void previous() { events.add("previous"); }
        @Override public void seekTo(long position) { events.add("seek:" + position); }
        @Override public void skipToQueueItem(long id) { events.add("queue:" + id); }
        @Override public String controllerPackage() { return controller; }
    }
}
