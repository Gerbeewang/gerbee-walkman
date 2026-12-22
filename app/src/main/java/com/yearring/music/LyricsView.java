package com.yearring.music;

import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.view.ViewParent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.function.LongConsumer;

/** A lyrics viewport that leaves manual browsing in the listener's control. */
public final class LyricsView extends FrameLayout {
    private final MusicTheme.Palette theme;
    private final LyricsScrollView scroll;
    private final LinearLayout lines;
    private final Button followButton;
    private final List<TextView> lineViews = new ArrayList<>();
    private LyricsDocument document = LyricsDocument.empty();
    private LongConsumer seekListener;
    private int activeLine = -1;
    private boolean followingPlayback = true;
    private boolean released;
    private int callbackGeneration;
    private Runnable pendingScroll;

    public LyricsView(Context context) {
        super(context);
        theme = MusicTheme.palette(context);
        MusicTheme.applyRootBackground(this);
        scroll = new LyricsScrollView(context);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(OVER_SCROLL_IF_CONTENT_SCROLLS);
        scroll.setClipToPadding(false);
        scroll.setContentDescription("歌词，可上下滑动浏览");
        addView(scroll, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        lines = new LinearLayout(context);
        lines.setOrientation(LinearLayout.VERTICAL);
        lines.setPadding(dp(24), dp(36), dp(24), dp(80));
        scroll.addView(lines, new ScrollView.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        followButton = new Button(context);
        followButton.setText("回到当前歌词");
        followButton.setTextSize(13);
        followButton.setAllCaps(false);
        followButton.setTextColor(theme.ON_ACCENT);
        followButton.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        followButton.setMinHeight(0);
        followButton.setMinimumHeight(0);
        followButton.setPadding(dp(18), 0, dp(18), 0);
        GradientDrawable background = new GradientDrawable();
        background.setColor(theme.ACCENT);
        background.setCornerRadius(dp(24));
        followButton.setBackground(background);
        followButton.setElevation(dp(5));
        followButton.setVisibility(GONE);
        followButton.setOnClickListener(view -> resumeFollowing());
        LayoutParams buttonParams = new LayoutParams(
                LayoutParams.WRAP_CONTENT, dp(48), Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        buttonParams.bottomMargin = dp(12);
        addView(followButton, buttonParams);
        showEmptyState();
    }

    public void setLyrics(LyricsDocument lyrics) {
        if (lyrics == document || (lyrics == null && document.isEmpty())) return;
        invalidateScroll();
        document = lyrics == null ? LyricsDocument.empty() : lyrics;
        activeLine = -1;
        followingPlayback = true;
        followButton.setVisibility(GONE);
        lineViews.clear();
        lines.removeAllViews();
        scroll.scrollTo(0, 0);
        updateVerticalPadding();
        if (document.isEmpty()) {
            showEmptyState();
            return;
        }
        final LyricsDocument displayedDocument = document;
        for (int i = 0; i < document.lines.size(); i++) {
            final LyricsDocument.Line lyric = document.lines.get(i);
            TextView row = new TextView(getContext());
            row.setText(lyric.text.isEmpty() ? "♪" : lyric.text);
            row.setTextColor(theme.MUTED);
            row.setTextSize(24);
            row.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setMinHeight(dp(56));
            row.setPadding(0, dp(12), 0, dp(12));
            row.setLineSpacing(dp(4), 1f);
            // Never change text size or weight on highlight: wrapped lines must stay put.
            if (document.synced) {
                row.setContentDescription(lyric.text + "，点按播放此句");
                row.setOnClickListener(view -> {
                    if (released || document != displayedDocument) return;
                    resumeFollowing();
                    if (seekListener != null) seekListener.accept(lyric.startMs);
                });
            }
            lineViews.add(row);
            lines.addView(row, new LinearLayout.LayoutParams(
                    LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        }
        updateVerticalPadding();
    }

    public void setActiveLine(int index) {
        int next = document.synced && index >= 0 && index < lineViews.size() ? index : -1;
        if (activeLine == next) return;
        if (activeLine >= 0) lineViews.get(activeLine).setTextColor(theme.MUTED);
        activeLine = next;
        if (activeLine >= 0) lineViews.get(activeLine).setTextColor(theme.ACCENT);
        scheduleFollow();
    }

    public void setOnSeekListener(LongConsumer listener) {
        seekListener = listener;
    }

    public boolean isFollowingPlayback() {
        return followingPlayback;
    }

    public void resumeFollowing() {
        if (released) return;
        followingPlayback = true;
        followButton.setVisibility(GONE);
        scheduleFollow();
    }

    /** Call when the owner discards this view; no delayed UI work survives it. */
    public void release() {
        released = true;
        seekListener = null;
        invalidateScroll();
    }

    private void pauseFollowing() {
        if (!followingPlayback) return;
        followingPlayback = false;
        invalidateScroll();
        if (document.synced && !document.isEmpty()) followButton.setVisibility(VISIBLE);
    }

    private void showEmptyState() {
        TextView empty = new TextView(getContext());
        empty.setText("暂无歌词\n让音乐陪你一会儿");
        empty.setTextColor(theme.MUTED);
        empty.setTextSize(17);
        empty.setGravity(Gravity.CENTER);
        empty.setLineSpacing(dp(8), 1f);
        lines.addView(empty, new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, dp(112)));
    }

    private void updateVerticalPadding() {
        int space = document.synced && !document.isEmpty()
                ? Math.max(dp(24), (getHeight() - dp(56)) / 2) : dp(32);
        lines.setPadding(dp(24), space, dp(24), Math.max(space, dp(80)));
    }

    private void invalidateScroll() {
        callbackGeneration++;
        if (pendingScroll != null) removeCallbacks(pendingScroll);
        pendingScroll = null;
    }

    private void scheduleFollow() {
        invalidateScroll();
        if (released || !followingPlayback || activeLine < 0 || !isAttachedToWindow()) return;
        final int generation = callbackGeneration;
        pendingScroll = () -> {
            pendingScroll = null;
            if (released || generation != callbackGeneration || !followingPlayback
                    || !isAttachedToWindow() || activeLine < 0) return;
            TextView row = lineViews.get(activeLine);
            int target = row.getTop() + row.getHeight() / 2 - scroll.getHeight() / 2;
            scroll.scrollTo(0, Math.max(0, target));
        };
        post(pendingScroll);
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        scheduleFollow();
    }

    @Override protected void onDetachedFromWindow() {
        invalidateScroll();
        super.onDetachedFromWindow();
    }

    @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        super.onSizeChanged(width, height, oldWidth, oldHeight);
        updateVerticalPadding();
        scheduleFollow();
    }

    @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        super.onLayout(changed, left, top, right, bottom);
        // A new document can be populated after this viewport has already been sized.
        scheduleFollow();
    }

    private int dp(float value) {
        return MusicTheme.dp(getContext(), value);
    }

    private final class LyricsScrollView extends ScrollView {
        private final int touchSlop;
        private float downY;
        private boolean tracking;

        LyricsScrollView(Context context) {
            super(context);
            touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        }

        @Override public boolean dispatchTouchEvent(MotionEvent event) {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                downY = event.getY();
                tracking = true;
                disallowParentIntercept(true);
            } else if (action == MotionEvent.ACTION_MOVE && tracking
                    && Math.abs(event.getY() - downY) > touchSlop) {
                pauseFollowing();
            }
            boolean handled = super.dispatchTouchEvent(event);
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                tracking = false;
                disallowParentIntercept(false);
            }
            return handled;
        }

        @Override public boolean executeKeyEvent(KeyEvent event) {
            boolean handled = super.executeKeyEvent(event);
            int key = event.getKeyCode();
            if (handled && event.getAction() == KeyEvent.ACTION_DOWN
                    && (key == KeyEvent.KEYCODE_DPAD_UP || key == KeyEvent.KEYCODE_DPAD_DOWN
                    || key == KeyEvent.KEYCODE_SPACE || key == KeyEvent.KEYCODE_PAGE_UP
                    || key == KeyEvent.KEYCODE_PAGE_DOWN || key == KeyEvent.KEYCODE_MOVE_HOME
                    || key == KeyEvent.KEYCODE_MOVE_END)) pauseFollowing();
            return handled;
        }

        @Override public boolean performAccessibilityAction(int action, Bundle arguments) {
            boolean handled = super.performAccessibilityAction(action, arguments);
            if (handled && (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                    || action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                    || action == AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP.getId()
                    || action == AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN.getId())) {
                pauseFollowing();
            }
            return handled;
        }

        private void disallowParentIntercept(boolean disallow) {
            ViewParent parent = getParent();
            if (parent != null) parent.requestDisallowInterceptTouchEvent(disallow);
        }
    }
}
