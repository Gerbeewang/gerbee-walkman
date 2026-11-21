package com.yearring.music;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.media.session.MediaSession;
import android.os.Parcelable;
import android.view.KeyEvent;

/**
 * In-process broadcast route for media buttons of the running playback session.
 *
 * <p>This receiver is <b>not exported</b> (see AndroidManifest.xml). A receiver that forwards every
 * {@link Intent#ACTION_MEDIA_BUTTON} while exported lets any installed app pause, skip or stop
 * playback, including on the lock screen, because {@code ACTION_MEDIA_BUTTON} is not a protected
 * broadcast and an explicit component bypasses the implicit-broadcast restrictions. System and
 * headset buttons are delivered through the {@link MediaSession} instead; only the app itself may
 * reach this class.
 */
public final class MediaButtonReceiver extends BroadcastReceiver {
    private static MediaSession activeSession;

    static void attach(MediaSession session) {
        activeSession = session;
    }

    static void detach(MediaSession session) {
        if (activeSession == session) activeSession = null;
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || !Intent.ACTION_MEDIA_BUTTON.equals(intent.getAction())) return;
        Parcelable event = intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT);
        MediaSession session = activeSession;
        if (event instanceof KeyEvent keyEvent) {
            MediaDiagnostics.recordKey("broadcast", keyEvent, "unknown");
        }
        // A stopped process has no restored queue; never start an empty foreground service.
        if (session == null || !(event instanceof KeyEvent keyEvent)) {
            MediaDiagnostics.record("broadcast", "ignored session=" + (session != null)
                    + " key=" + (event instanceof KeyEvent));
            return;
        }
        // Defence in depth: even if the component is reached, only dispatch while the session is
        // actually active. There is no reliable caller identity on API < 34, so the manifest's
        // android:exported="false" is the real control.
        boolean forwarded = session.getController().dispatchMediaButtonEvent(keyEvent);
        MediaDiagnostics.record("broadcast", "forwarded=" + forwarded + " key=" + keyEvent.getKeyCode());
    }
}

