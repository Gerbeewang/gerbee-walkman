package com.yearring.music;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.drawable.Drawable;

/** Small code-native icons, independent of font glyph availability. */
final class MusicIcon extends Drawable {
    enum Kind { DISCOVER, LIBRARY, HEART, SETTINGS, PLAY, PAUSE, NEXT, SEARCH }
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Kind kind;
    private final int size;

    MusicIcon(Kind kind, int color, int size) {
        this.kind = kind;
        this.size = size;
        paint.setColor(color);
        paint.setStrokeWidth(1.65f);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
    }

    @Override public void draw(Canvas canvas) {
        int saved = canvas.save();
        canvas.translate(getBounds().left, getBounds().top);
        canvas.scale(getBounds().width() / 24f, getBounds().height() / 24f);
        paint.setStyle(Paint.Style.STROKE);
        Path path = new Path();
        switch (kind) {
            case DISCOVER -> {
                canvas.drawCircle(12, 12, 9, paint);
                path.moveTo(15.5f, 8.5f); path.lineTo(13.5f, 13.5f);
                path.lineTo(8.5f, 15.5f); path.lineTo(10.5f, 10.5f); path.close();
                canvas.drawPath(path, paint);
            }
            case LIBRARY -> {
                canvas.drawRoundRect(3, 5, 8, 20, 1, 1, paint);
                canvas.drawRoundRect(11, 3, 16, 20, 1, 1, paint);
                canvas.drawLine(19, 6, 22, 19, paint);
            }
            case HEART -> {
                path.moveTo(12, 20); path.cubicTo(8, 17, 3, 13, 3, 8);
                path.cubicTo(3, 3, 9, 2, 12, 7); path.cubicTo(15, 2, 21, 3, 21, 8);
                path.cubicTo(21, 13, 16, 17, 12, 20); canvas.drawPath(path, paint);
            }
            case SETTINGS -> {
                canvas.drawLine(5, 3, 5, 21, paint); canvas.drawLine(12, 3, 12, 21, paint);
                canvas.drawLine(19, 3, 19, 21, paint);
                paint.setStyle(Paint.Style.FILL); canvas.drawCircle(5, 8, 3, paint);
                canvas.drawCircle(12, 16, 3, paint); canvas.drawCircle(19, 10, 3, paint);
            }
            case PLAY, NEXT -> {
                paint.setStyle(Paint.Style.FILL);
                path.moveTo(7, 4); path.lineTo(19, 12); path.lineTo(7, 20); path.close();
                canvas.drawPath(path, paint);
                if (kind == Kind.NEXT) canvas.drawRoundRect(20, 4, 22, 20, 1, 1, paint);
            }
            case PAUSE -> {
                paint.setStyle(Paint.Style.FILL);
                canvas.drawRoundRect(6, 4, 10, 20, 1, 1, paint);
                canvas.drawRoundRect(14, 4, 18, 20, 1, 1, paint);
            }
            case SEARCH -> {
                canvas.drawCircle(10, 10, 6, paint); canvas.drawLine(15, 15, 21, 21, paint);
            }
        }
        canvas.restoreToCount(saved);
    }
    @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); invalidateSelf(); }
    @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); invalidateSelf(); }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    @Override public int getIntrinsicWidth() { return size; }
    @Override public int getIntrinsicHeight() { return size; }
}
