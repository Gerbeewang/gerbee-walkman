package com.yearring.music;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.app.Activity;
import android.os.Looper;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;

/** Regressions for the previously unscrollable lyrics, using dispatched touch events. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = {28, 35}, manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
public class LyricsViewTest {
    private ActivityController<Activity> controller;
    private TrackingParent parent;
    private LyricsView view;
    private ScrollView scroll;
    private LinearLayout rows;
    private Button follow;

    @Before public void setUp() {
        controller = Robolectric.buildActivity(Activity.class).setup();
        Activity activity = controller.get();
        parent = new TrackingParent(activity);
        view = new LyricsView(activity);
        parent.addView(view, new FrameLayout.LayoutParams(-1, -1));
        activity.setContentView(parent);
        controller.visible();
        scroll = (ScrollView) view.getChildAt(0);
        rows = (LinearLayout) scroll.getChildAt(0);
        follow = (Button) view.getChildAt(1);
        shadowOf(Looper.getMainLooper()).idle();
        view.setLyrics(document("原曲", 60, true));
        layoutAndDrain();
    }

    @After public void tearDown() {
        view.release();
        controller.pause().stop().destroy();
    }

    @Test public void verticalDragReallyScrollsAndPlaybackCannotPullItBack() {
        view.setActiveLine(0);
        layoutAndDrain();
        int start = scroll.getScrollY();
        dragAndCancel();
        assertFalse(view.isFollowingPlayback());
        assertTrue("Lyrics must move with the finger", scroll.getScrollY() > start);
        int browsedPosition = scroll.getScrollY();

        view.setActiveLine(35);
        layoutAndDrain();
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(30));
        assertEquals("Playback must not reclaim manual browsing, even later",
                browsedPosition, scroll.getScrollY());
        assertEquals(View.VISIBLE, follow.getVisibility());
        assertFalse(parent.disallowIntercept);
    }

    @Test public void movementBelowTouchSlopDoesNotDisableFollowing() {
        int slop = ViewConfiguration.get(view.getContext()).getScaledTouchSlop();
        long down = SystemClock.uptimeMillis();
        touch(MotionEvent.ACTION_DOWN, 320, down, down);
        assertTrue(parent.disallowIntercept);
        touch(MotionEvent.ACTION_MOVE, 320 - slop / 2f, down, down + 20);
        touch(MotionEvent.ACTION_UP, 320 - slop / 2f, down, down + 40);
        assertTrue(view.isFollowingPlayback());
        assertFalse(parent.disallowIntercept);
    }

    @Test public void keyboardBrowsingPausesAutomaticFollowing() {
        assertTrue(scroll.executeKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN)));
        assertFalse(view.isFollowingPlayback());
        assertEquals(View.VISIBLE, follow.getVisibility());
    }

    @Test public void accessibilityBrowsingPausesAutomaticFollowing() {
        assertTrue(scroll.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null));
        assertFalse(view.isFollowingPlayback());
        view.setActiveLine(40);
        layoutAndDrain();
        assertEquals(View.VISIBLE, follow.getVisibility());
    }

    @Test public void returnButtonRestoresFollowingAndCentersCurrentLine() {
        dragAndCancel();
        view.setActiveLine(40);
        int manualPosition = scroll.getScrollY();
        follow.performClick();
        layoutAndDrain();
        assertTrue(view.isFollowingPlayback());
        assertEquals(View.GONE, follow.getVisibility());
        assertTrue(scroll.getScrollY() > manualPosition);
        View current = rows.getChildAt(40);
        assertEquals(current.getTop() + current.getHeight() / 2,
                scroll.getScrollY() + scroll.getHeight() / 2, 1);
    }

    @Test public void pendingFollowIsCancelledAsSoonAsManualDragStarts() {
        view.setActiveLine(45); // Callback is queued, but has not run yet.
        dragAndCancel();
        int manualPosition = scroll.getScrollY();
        shadowOf(Looper.getMainLooper()).idle();
        assertFalse(view.isFollowingPlayback());
        assertEquals(manualPosition, scroll.getScrollY());
    }

    @Test public void switchingSongsCannotRunOldScrollTaskAgainstNewLyrics() {
        view.setActiveLine(50); // Queued for the old, longer document.
        view.setLyrics(document("新曲", 2, true));
        view.setActiveLine(0);
        layoutAndDrain();
        assertEquals(2, rows.getChildCount());
        assertEquals("新曲 0", ((TextView) rows.getChildAt(0)).getText().toString());
        View firstLine = rows.getChildAt(0);
        assertEquals("New song should center its first line, regardless of measured font height",
                firstLine.getTop() + firstLine.getHeight() / 2,
                scroll.getScrollY() + scroll.getHeight() / 2, 1);
        assertTrue(view.isFollowingPlayback());
    }

    @Test public void syncedLineClickSeeksAndResumesFollowing() {
        List<Long> seeks = new ArrayList<>();
        view.setOnSeekListener(seeks::add);
        dragAndCancel();
        rows.getChildAt(12).performClick();
        assertEquals(List.of(12000L), seeks);
        assertTrue(view.isFollowingPlayback());
        assertEquals(View.GONE, follow.getVisibility());
    }

    @Test public void plainLyricsCanBeBrowsedWithoutSeeking() {
        List<Long> seeks = new ArrayList<>();
        view.setOnSeekListener(seeks::add);
        view.setLyrics(document("纯文本", 60, false));
        layoutAndDrain();
        rows.getChildAt(12).performClick();
        assertTrue(seeks.isEmpty());
        dragAndCancel();
        assertTrue(scroll.getScrollY() > 0);
        assertEquals(View.GONE, follow.getVisibility());
    }

    @Test public void repeatedPlaybackSnapshotKeepsManualBrowsingInPlace() {
        LyricsDocument lyrics = document("重复快照", 60, true);
        view.setLyrics(lyrics);
        layoutAndDrain();
        dragAndCancel();
        int position = scroll.getScrollY();
        view.setLyrics(lyrics);
        view.setActiveLine(40);
        layoutAndDrain();
        assertFalse(view.isFollowingPlayback());
        assertEquals(position, scroll.getScrollY());
    }

    @Test public void highlightingWrappedLyricsDoesNotChangeAnyRowGeometry() {
        List<LyricsDocument.Line> lyrics = List.of(
                new LyricsDocument.Line(0, "这是一句足够长的歌词，需要换行，并且高亮之后不应该改变行高"),
                new LyricsDocument.Line(1000, "短句"));
        view.setLyrics(new LyricsDocument(lyrics, true));
        layoutAndDrain();
        int firstHeight = rows.getChildAt(0).getHeight();
        int secondTop = rows.getChildAt(1).getTop();
        view.setActiveLine(0);
        layoutAndDrain();
        assertEquals(firstHeight, rows.getChildAt(0).getHeight());
        assertEquals(secondTop, rows.getChildAt(1).getTop());
        view.setActiveLine(1);
        layoutAndDrain();
        assertEquals(firstHeight, rows.getChildAt(0).getHeight());
        assertEquals(secondTop, rows.getChildAt(1).getTop());
    }

    @Test public void detachedOrReleasedViewDoesNotExecuteQueuedScrollsOrSeeks() {
        List<Long> seeks = new ArrayList<>();
        view.setOnSeekListener(seeks::add);
        view.setActiveLine(40);
        parent.removeView(view);
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals(0, scroll.getScrollY());
        parent.addView(view);
        view.release();
        layoutAndDrain();
        rows.getChildAt(40).performClick();
        assertTrue(seeks.isEmpty());
        assertEquals(0, scroll.getScrollY());
    }

    @Test public void emptyLyricsShowAnExplanationAndNoReturnButton() {
        view.setLyrics(LyricsDocument.empty());
        view.setActiveLine(100);
        layoutAndDrain();
        assertTrue(((TextView) rows.getChildAt(0)).getText().toString().contains("暂无歌词"));
        assertEquals(View.GONE, follow.getVisibility());
    }

    private void dragAndCancel() {
        long down = SystemClock.uptimeMillis();
        touch(MotionEvent.ACTION_DOWN, 380, down, down);
        touch(MotionEvent.ACTION_MOVE, 280, down, down + 100);
        touch(MotionEvent.ACTION_MOVE, 100, down, down + 200);
        touch(MotionEvent.ACTION_CANCEL, 100, down, down + 300);
    }

    private void touch(int action, float y, long down, long time) {
        MotionEvent event = MotionEvent.obtain(down, time, action, 150, y, 0);
        view.dispatchTouchEvent(event);
        event.recycle();
    }

    private void layoutAndDrain() {
        parent.measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY));
        parent.layout(0, 0, 400, 600);
        shadowOf(Looper.getMainLooper()).idle();
    }

    private LyricsDocument document(String prefix, int count, boolean synced) {
        List<LyricsDocument.Line> lyrics = new ArrayList<>();
        for (int i = 0; i < count; i++) lyrics.add(new LyricsDocument.Line(i * 1000L, prefix + " " + i));
        return new LyricsDocument(lyrics, synced);
    }

    private static final class TrackingParent extends FrameLayout {
        boolean disallowIntercept;

        TrackingParent(Activity activity) { super(activity); }

        @Override public void requestDisallowInterceptTouchEvent(boolean disallow) {
            disallowIntercept = disallow;
            super.requestDisallowInterceptTouchEvent(disallow);
        }
    }
}
