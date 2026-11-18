package com.yearring.music;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Rect;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, qualifiers = "mdpi")
public class NowPlayingViewTest {
    @Test public void controlsAndArtworkFitShortPhoneWithoutPageScrolling() {
        assertControlsFit(320, 518);
    }

    @Test public void controlsAndArtworkFitTallPhoneWithoutPageScrolling() {
        assertControlsFit(393, 802);
    }

    @Test public void advancingTrackKeepsLyricsSelectedAndDoesNotNestTheLyricsScroller() {
        NowPlayingView player = player(new RecordingActions());
        View tab = described(player, "查看歌词");
        tab.performClick();
        player.setSong(song("second"));
        assertTrue(tab.isSelected());
        assertFalse(described(player, "查看专辑封面").isSelected());
        LyricsView lyrics = findType(player, LyricsView.class);
        assertEquals(View.VISIBLE, lyrics.getVisibility());
        ViewParent ancestor = lyrics.getParent();
        while (ancestor instanceof View) {
            assertFalse("Lyrics must own scrolling; outer ScrollView steals drag", ancestor instanceof ScrollView);
            ancestor = ancestor.getParent();
        }
    }

    @Test public void serviceProgressCannotPullTheThumbBackDuringADrag() {
        RecordingActions actions = new RecordingActions();
        NowPlayingView player = player(actions);
        layout(player, 393, 802);
        player.setProgress(15000, 180000);
        SeekBar seek = findType(player, SeekBar.class);
        touch(seek, MotionEvent.ACTION_DOWN, seek.getWidth() * 0.5f);
        int chosenPosition = seek.getProgress();
        assertTrue(chosenPosition > 15000);
        player.setProgress(16000, 180000);
        assertEquals(chosenPosition, seek.getProgress());
        touch(seek, MotionEvent.ACTION_MOVE, seek.getWidth() * 0.75f);
        assertEquals("Dragging should commit only when the finger lifts", 0, actions.seekCalls);
        touch(seek, MotionEvent.ACTION_UP, seek.getWidth() * 0.75f);
        assertEquals(1, actions.seekCalls);
        assertEquals(seek.getProgress(), actions.seekPosition);
        assertTrue(actions.seekPosition > chosenPosition);
        player.setProgress(140000, 180000);
        assertEquals(140000, seek.getProgress());
    }

    @Test public void keyboardAdjustmentCommitsSeekWithoutTouchTracking() {
        RecordingActions actions = new RecordingActions();
        NowPlayingView player = player(actions);
        player.setProgress(15000, 180000);
        SeekBar seek = findType(player, SeekBar.class);
        seek.setKeyProgressIncrement(1000);
        assertTrue(seek.onKeyDown(KeyEvent.KEYCODE_DPAD_RIGHT,
                new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT)));
        assertEquals(16000, actions.seekPosition);
        assertEquals(1, actions.seekCalls);
        player.setProgress(17000, 180000);
        assertEquals("Service snapshots must not seek back into the service", 1, actions.seekCalls);
    }

    @Test public void accessibilityAdjustmentCommitsSeekWithoutTouchTracking() {
        RecordingActions actions = new RecordingActions();
        NowPlayingView player = player(actions);
        player.setProgress(15000, 180000);
        SeekBar seek = findType(player, SeekBar.class);
        assertTrue(seek.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null));
        assertTrue(actions.seekPosition > 15000);
        assertEquals(seek.getProgress(), actions.seekPosition);
        assertEquals(1, actions.seekCalls);
    }

    @Test public void timeLabelsGrowWithSystemFontSizeInsteadOfBeingClipped() {
        Context base = RuntimeEnvironment.getApplication();
        Configuration config = new Configuration(base.getResources().getConfiguration());
        config.fontScale = 2f;
        Context largeFontContext = base.createConfigurationContext(config);
        NowPlayingView player = new NowPlayingView(largeFontContext, new RecordingActions());
        player.setSong(song("large-font"));
        player.setProgress(15000, 180000);
        layout(player, 320, 518);
        TextView elapsed = textView(player, "0:15");
        assertNotNull(elapsed);
        assertTrue("The scenario must actually use larger text", elapsed.getTextSize() > 18);
        assertTrue("Time label must fit all text lines", elapsed.getHeight() >= elapsed.getLayout().getHeight());
        assertTrue("Time row expands beyond the old fixed 18dp", ((View) elapsed.getParent()).getHeight() > 18);
        View bottomControl = described(player, "选择播放速度");
        Rect bounds = new Rect(0, 0, bottomControl.getWidth(), bottomControl.getHeight());
        player.offsetDescendantRectToMyCoords(bottomControl, bounds);
        assertTrue("Larger text must leave the bottom controls reachable", bounds.bottom <= 518);
        player.release();
    }

    @Test public void playerButtonsDispatchAndReleaseDisconnectsCallbacks() {
        RecordingActions actions = new RecordingActions();
        NowPlayingView player = player(actions);
        described(player, "下一首").performClick();
        described(player, "上一首").performClick();
        described(player, "播放").performClick();
        assertEquals(1, actions.next);
        assertEquals(1, actions.previous);
        assertEquals(1, actions.toggle);
        player.setPlayback(true, false);
        assertNotNull(described(player, "暂停"));
        player.release();
        described(player, "下一首").performClick();
        described(player, "上一首").performClick();
        described(player, "暂停").performClick();
        assertEquals(1, actions.next);
        assertEquals(1, actions.previous);
        assertEquals(1, actions.toggle);
    }

    @Test public void unknownOrInvalidDurationDoesNotCreateNegativeProgress() {
        NowPlayingView player = player(new RecordingActions());
        player.setProgress(-5, -12);
        SeekBar seek = findType(player, SeekBar.class);
        assertEquals(0, seek.getProgress());
        assertEquals(1, seek.getMax());
        player.setProgress(999000, 150000);
        assertEquals(150000, seek.getProgress());
    }

    private static void assertControlsFit(int width, int height) {
        NowPlayingView player = player(new RecordingActions());
        layout(player, width, height);
        for (String label : new String[] {"上一首", "下一首", "播放", "播放进度", "选择均衡器", "选择播放速度", "查看歌词"}) {
            View control = described(player, label);
            Rect bounds = new Rect(0, 0, control.getWidth(), control.getHeight());
            player.offsetDescendantRectToMyCoords(control, bounds);
            assertTrue(label + " bottom within viewport", bounds.bottom <= height);
            assertTrue(label + " top within viewport", bounds.top >= 0);
            assertTrue(label + " left within viewport", bounds.left >= 0);
            assertTrue(label + " right within viewport", bounds.right <= width);
            assertTrue(label + " has a usable touch height", control.getHeight() >= 48);
        }
        assertTrue("Cover remains visible on short screens", player.artworkView().getHeight() >= 100);
        assertEquals(player.artworkView().getHeight(), player.artworkView().getWidth());
        player.release();
    }

    private static NowPlayingView player(RecordingActions actions) {
        NowPlayingView player = new NowPlayingView(RuntimeEnvironment.getApplication(), actions);
        player.setSong(song("first"));
        return player;
    }

    private static Song song(String id) {
        return new Song(id, "夜晚的声音", "Gerbee", "慢慢听", "", "", 2026, 180, false, "mp3", "audio/mpeg", "");
    }

    private static void layout(View view, int width, int height) {
        view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
        view.layout(0, 0, width, height);
    }

    private static void touch(View view, int action, float x) {
        MotionEvent event = MotionEvent.obtain(0, 0, action, x, view.getHeight() / 2f, 0);
        try { view.onTouchEvent(event); } finally { event.recycle(); }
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

    private static <T extends View> T findType(View root, Class<T> type) {
        if (type.isInstance(root)) return type.cast(root);
        if (root instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) root;
            for (int i = 0; i < group.getChildCount(); i++) {
                T result = findType(group.getChildAt(i), type);
                if (result != null) return result;
            }
        }
        return null;
    }

    private static TextView textView(View root, String text) {
        if (root instanceof TextView && text.contentEquals(((TextView) root).getText())) return (TextView) root;
        if (root instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) root;
            for (int i = 0; i < group.getChildCount(); i++) {
                TextView result = textView(group.getChildAt(i), text);
                if (result != null) return result;
            }
        }
        return null;
    }

    private static final class RecordingActions implements NowPlayingView.Actions {
        int next;
        int previous;
        int toggle;
        int seekPosition = -1;
        int seekCalls;
        public void close() { }
        public void more() { }
        public void previous() { previous++; }
        public void toggle() { toggle++; }
        public void next() { next++; }
        public void seekTo(int position) { seekPosition = position; seekCalls++; }
        public void chooseMode() { }
        public void chooseEqualizer() { }
        public void chooseSpeed() { }
    }
}
