package com.yearring.music;

import android.content.Intent;
import android.media.session.MediaSession;
import android.os.Parcelable;
import android.util.Log;
import android.view.KeyEvent;

/** Routes both AVRCP transport commands and media key events to the same controls. */
final class PlaybackMediaSessionCallback extends MediaSession.Callback {
    interface Controls {
        void play();
        void pause();
        void stop();
        void next();
        void previous();
        void seekTo(long position);
        void skipToQueueItem(long id);
        default String controllerPackage() { return "unknown"; }
    }

    private final Controls controls;

    PlaybackMediaSessionCallback(Controls controls) {
        this.controls = controls;
    }

    @Override
    public boolean onMediaButtonEvent(Intent intent) {
        if (intent == null || !Intent.ACTION_MEDIA_BUTTON.equals(intent.getAction())) return false;
        Parcelable extra = intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT);
        if (!(extra instanceof KeyEvent event)) return false;
        MediaDiagnostics.recordKey("session", event, controls.controllerPackage());
        int key = event.getKeyCode();
        boolean supported = switch (key) {
            case KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE,
                    KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK,
                    KeyEvent.KEYCODE_MEDIA_STOP, KeyEvent.KEYCODE_MEDIA_NEXT,
                    KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,
                    KeyEvent.KEYCODE_MEDIA_REWIND -> true;
            default -> false;
        };
        if (!supported) return false;
        // Keep Android's single/double-tap headset behavior and pending-tap ordering.
        if (event.getAction() != KeyEvent.ACTION_DOWN) return true;
        boolean toggleKey = key == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
                || key == KeyEvent.KEYCODE_HEADSETHOOK;
        if (event.getRepeatCount() != 0 && !toggleKey) return true;
        Log.d("GerbeeMedia", "key=" + key + " repeat=" + event.getRepeatCount());
        return super.onMediaButtonEvent(intent);
    }

    private void recordCommand(String command) {
        Log.d("GerbeeMedia", command);
        MediaDiagnostics.recordCommand(command, controls.controllerPackage());
    }

    @Override public void onPlay() { recordCommand("play"); controls.play(); }
    @Override public void onPause() { recordCommand("pause"); controls.pause(); }
    @Override public void onStop() { recordCommand("stop"); controls.stop(); }
    @Override public void onSkipToNext() { recordCommand("next"); controls.next(); }
    @Override public void onSkipToPrevious() { recordCommand("previous"); controls.previous(); }
    // Some car stereos use FF/REW for their track buttons.
    @Override public void onFastForward() { recordCommand("fast_forward"); controls.next(); }
    @Override public void onRewind() { recordCommand("rewind"); controls.previous(); }
    @Override public void onSeekTo(long position) { recordCommand("seek position=" + position); controls.seekTo(position); }
    @Override public void onSkipToQueueItem(long id) {
        recordCommand("queue_item id=" + id);
        controls.skipToQueueItem(id);
    }
}
