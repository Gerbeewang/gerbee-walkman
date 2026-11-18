package com.yearring.music;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;

public final class WaveformSeekBar extends View {
    public interface Listener {
        void onSeekStart();
        void onSeekChanged(int progress);
        void onSeekEnd(int progress);
    }

    private final Paint playedPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint remainingPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint thumbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private int max = 1;
    private int progress;
    private boolean playing;
    private boolean dragging;
    private float phase;
    private Listener listener;

    public WaveformSeekBar(Context context) {
        this(context, null);
    }

    public WaveformSeekBar(Context context, AttributeSet attrs) {
        super(context, attrs);
        playedPaint.setColor(Color.rgb(216, 74, 58));
        playedPaint.setStrokeCap(Paint.Cap.ROUND);
        remainingPaint.setColor(Color.rgb(203, 199, 205));
        remainingPaint.setStrokeCap(Paint.Cap.ROUND);
        thumbPaint.setColor(Color.rgb(216, 74, 58));
        setMinimumHeight(Math.round(dp(58)));
    }

    public void setListener(Listener listener) {
        this.listener = listener;
    }

    public void setMax(int max) {
        this.max = Math.max(1, max);
        progress = Math.min(progress, this.max);
        invalidate();
    }

    public void setProgress(int progress) {
        if (dragging) return;
        this.progress = Math.max(0, Math.min(max, progress));
        invalidate();
    }

    public void setPlaying(boolean playing) {
        this.playing = playing;
        if (playing) postInvalidateOnAnimation();
        else invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float width = getWidth() - dp(24);
        float centerY = getHeight() / 2f;
        float startX = dp(12);
        int bars = Math.max(28, (int) (width / dp(7)));
        float gap = width / bars;
        float playedRatio = progress / (float) max;
        if (playing && !dragging) phase += 0.075f;

        playedPaint.setStrokeWidth(dp(3));
        remainingPaint.setStrokeWidth(dp(3));
        for (int i = 0; i <= bars; i++) {
            float ratio = i / (float) bars;
            float x = startX + i * gap;
            float base = (float) (
                    Math.sin(i * 0.73 + phase)
                            + 0.55 * Math.sin(i * 0.29 - phase * 1.7)
                            + 0.25 * Math.cos(i * 1.21 + phase * 0.6)
            );
            float movement = playing ? (float) Math.sin(phase * 1.4 + i * 0.17) * 0.15f : 0f;
            float normalized = Math.min(1f, Math.abs(base) / 1.65f + movement);
            float halfHeight = dp(4) + normalized * dp(13);
            Paint paint = ratio <= playedRatio ? playedPaint : remainingPaint;
            canvas.drawLine(x, centerY - halfHeight, x, centerY + halfHeight, paint);
        }

        float thumbX = startX + width * playedRatio;
        canvas.drawCircle(thumbX, centerY, dp(dragging ? 6 : 4), thumbPaint);
        if (playing && !dragging) postInvalidateOnAnimation();
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN -> {
                dragging = true;
                getParent().requestDisallowInterceptTouchEvent(true);
                if (listener != null) listener.onSeekStart();
                updateFromTouch(event.getX());
                return true;
            }
            case MotionEvent.ACTION_MOVE -> {
                updateFromTouch(event.getX());
                return true;
            }
            case MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                updateFromTouch(event.getX());
                dragging = false;
                getParent().requestDisallowInterceptTouchEvent(false);
                if (listener != null) listener.onSeekEnd(progress);
                invalidate();
                return true;
            }
            default -> {
                return super.onTouchEvent(event);
            }
        }
    }

    private void updateFromTouch(float x) {
        float start = dp(12);
        float width = Math.max(1, getWidth() - dp(24));
        float ratio = Math.max(0f, Math.min(1f, (x - start) / width));
        progress = Math.round(max * ratio);
        if (listener != null) listener.onSeekChanged(progress);
        invalidate();
    }

    private float dp(float value) {
        return value * getResources().getDisplayMetrics().density;
    }
}
