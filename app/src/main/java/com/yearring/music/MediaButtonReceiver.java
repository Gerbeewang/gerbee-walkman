package com.yearring.music;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.media.session.MediaSession;
import android.os.Parcelable;
import android.view.KeyEvent;

/** Legacy/OEM broadcast route for the currently running playback session. */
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
        if (session != null && event instanceof KeyEvent keyEvent) {
            boolean forwarded = session.getController().dispatchMediaButtonEvent(keyEvent);
            MediaDiagnostics.record("broadcast", "session=true forwarded=" + forwarded);
        } else {
            MediaDiagnostics.record("broadcast", "ignored session=" + (session != null)
                    + " key=" + (event instanceof KeyEvent));
        }
    }
}
