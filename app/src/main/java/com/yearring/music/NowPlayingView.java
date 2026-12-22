package com.yearring.music;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import java.util.Locale;
import java.util.Objects;

/** A bounded player surface: only LyricsView owns a vertical scrolling gesture. */
public final class NowPlayingView extends LinearLayout {
    public interface Actions {
        void close();
        void more();
        void previous();
        void toggle();
        void next();
        void seekTo(int positionMs);
        void chooseMode();
        void chooseEqualizer();
        void chooseSpeed();
    }

    private final MusicTheme.Palette theme;
    private Actions actions;
    private final ImageView artwork;
    private final FrameLayout artStage;
    private final LyricsView lyrics;
    private final TextView coverTab;
    private final TextView lyricsTab;
    private final TextView heading;
    private final TextView title;
    private final TextView artist;
    private final TextView elapsed;
    private final TextView total;
    private final TextView mode;
    private final SeekBar seek;
    private final ImageButton toggle;
    private final LinearLayout controls;
    private final LinearLayout songInfo;
    private final LinearLayout tools;
    private final LinearLayout tabs;
    private String songId;
    private boolean userSeeking;
    private boolean released;
    private int layoutMode = -1;

    public NowPlayingView(Context context) { this(context, null); }

    public NowPlayingView(Context context, Actions actions) {
        super(context);
        theme = MusicTheme.palette(context);
        this.actions = actions;
        setOrientation(VERTICAL);
        MusicTheme.applyRootBackground(this);

        LinearLayout header = row();
        ImageButton close = iconButton(Icon.COLLAPSE, theme.TEXT, "收起播放器", false);
        header.addView(close, new LayoutParams(dp(48), dp(48)));
        close.setOnClickListener(v -> { if (this.actions != null) this.actions.close(); });
        heading = label("正在播放", 11, theme.MUTED, false);
        heading.setLetterSpacing(0.18f);
        heading.setGravity(Gravity.CENTER);
        header.addView(heading, new LayoutParams(0, dp(48), 1));
        ImageButton more = iconButton(Icon.MORE, theme.TEXT, "更多歌曲操作", false);
        header.addView(more, new LayoutParams(dp(48), dp(48)));
        more.setOnClickListener(v -> { if (this.actions != null) this.actions.more(); });
        addView(header, new LayoutParams(LayoutParams.MATCH_PARENT, dp(48)));

        tabs = row();
        tabs.setPadding(dp(3), dp(3), dp(3), dp(3));
        tabs.setBackground(round(theme.SURFACE, 28));
        coverTab = tab("封面", "查看专辑封面");
        lyricsTab = tab("歌词", "查看歌词");
        tabs.addView(coverTab, new LayoutParams(0, LayoutParams.MATCH_PARENT, 1));
        tabs.addView(lyricsTab, new LayoutParams(0, LayoutParams.MATCH_PARENT, 1));
        LayoutParams tabParams = new LayoutParams(dp(192), dp(54));
        tabParams.gravity = Gravity.CENTER_HORIZONTAL;
        addView(tabs, tabParams);
        coverTab.setOnClickListener(v -> showLyrics(false));
        lyricsTab.setOnClickListener(v -> showLyrics(true));

        FrameLayout focus = new FrameLayout(context);
        addView(focus, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1));
        artStage = new ArtworkStage(context);
        focus.addView(artStage, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        FrameLayout artCard = new FrameLayout(context);
        artCard.setBackground(round(theme.SURFACE, 24));
        artCard.setClipToOutline(true);
        FrameLayout.LayoutParams artParams = new FrameLayout.LayoutParams(0, 0, Gravity.CENTER);
        artStage.addView(artCard, artParams);
        View emptyArtwork = new View(context);
        emptyArtwork.setBackground(new PlaceholderArtwork());
        emptyArtwork.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        artCard.addView(emptyArtwork, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        artwork = new ImageView(context);
        artwork.setScaleType(ImageView.ScaleType.CENTER_CROP);
        artwork.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        artCard.addView(artwork, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        lyrics = new LyricsView(context);
        if (theme.customWallpaper) {
            lyrics.setBackgroundColor(Color.TRANSPARENT);
        }
        lyrics.setOnSeekListener(position -> {
            if (this.actions != null) this.actions.seekTo((int) Math.min(Integer.MAX_VALUE, Math.max(0, position)));
        });
        focus.addView(lyrics, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        songInfo = new LinearLayout(context);
        songInfo.setOrientation(VERTICAL);
        songInfo.setGravity(Gravity.CENTER_VERTICAL);
        title = label("Gerbee 随身听", 28, theme.TEXT, true);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) title.setAccessibilityHeading(true);
        songInfo.addView(title, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        artist = label("让音乐陪着你", 13, theme.MUTED, false);
        artist.setSingleLine(true);
        artist.setEllipsize(TextUtils.TruncateAt.END);
        LayoutParams artistParams = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        artistParams.topMargin = dp(5);
        songInfo.addView(artist, artistParams);
        addView(songInfo, new LayoutParams(LayoutParams.MATCH_PARENT, dp(72)));

        seek = new SeekBar(context);
        seek.setContentDescription("播放进度");
        seek.setMax(1);
        seek.setProgressTintList(ColorStateList.valueOf(theme.ACCENT));
        seek.setProgressBackgroundTintList(ColorStateList.valueOf(theme.SURFACE_HIGH));
        seek.setThumbTintList(ColorStateList.valueOf(theme.ACCENT));
        seek.setSplitTrack(false);
        seek.setPadding(dp(8), 0, dp(8), 0);
        addView(seek, new LayoutParams(LayoutParams.MATCH_PARENT, dp(48)));
        LinearLayout time = row();
        elapsed = label("0:00", 11, theme.MUTED, false);
        elapsed.setFontFeatureSettings("tnum");
        elapsed.setGravity(Gravity.CENTER_VERTICAL);
        total = label("0:00", 11, theme.MUTED, false);
        total.setFontFeatureSettings("tnum");
        total.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        time.addView(elapsed, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
        time.addView(total, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
        time.setPadding(dp(8), 0, dp(8), 0);
        time.setMinimumHeight(dp(18));
        addView(time, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int value, boolean fromUser) {
                if (fromUser) {
                    elapsed.setText(formatTime(value));
                    // Keyboard and accessibility actions do not start/stop touch tracking.
                    if (!userSeeking && NowPlayingView.this.actions != null) {
                        NowPlayingView.this.actions.seekTo(value);
                    }
                }
            }
            @Override public void onStartTrackingTouch(SeekBar bar) { userSeeking = true; }
            @Override public void onStopTrackingTouch(SeekBar bar) {
                userSeeking = false;
                if (NowPlayingView.this.actions != null) NowPlayingView.this.actions.seekTo(bar.getProgress());
            }
        });

        controls = row();
        controls.setGravity(Gravity.CENTER);
        ImageButton previous = iconButton(Icon.PREVIOUS, theme.TEXT, "上一首", false);
        ImageButton next = iconButton(Icon.NEXT, theme.TEXT, "下一首", false);
        toggle = iconButton(Icon.PLAY, theme.ON_ACCENT, "播放", true);
        FrameLayout before = new FrameLayout(context);
        before.addView(previous, new FrameLayout.LayoutParams(dp(64), dp(64), Gravity.CENTER));
        controls.addView(before, new LayoutParams(0, LayoutParams.MATCH_PARENT, 1));
        controls.addView(toggle, new LayoutParams(dp(76), dp(76)));
        FrameLayout after = new FrameLayout(context);
        after.addView(next, new FrameLayout.LayoutParams(dp(64), dp(64), Gravity.CENTER));
        controls.addView(after, new LayoutParams(0, LayoutParams.MATCH_PARENT, 1));
        addView(controls, new LayoutParams(LayoutParams.MATCH_PARENT, dp(96)));
        previous.setOnClickListener(v -> { if (this.actions != null) this.actions.previous(); });
        toggle.setOnClickListener(v -> { if (this.actions != null) this.actions.toggle(); });
        next.setOnClickListener(v -> { if (this.actions != null) this.actions.next(); });

        tools = row();
        mode = tool("顺序播放", "选择播放模式");
        TextView equalizer = tool("均衡器", "选择均衡器");
        TextView speed = tool("倍速", "选择播放速度");
        tools.addView(mode, new LayoutParams(0, LayoutParams.MATCH_PARENT, 1));
        tools.addView(equalizer, new LayoutParams(0, LayoutParams.MATCH_PARENT, 1));
        tools.addView(speed, new LayoutParams(0, LayoutParams.MATCH_PARENT, 1));
        addView(tools, new LayoutParams(LayoutParams.MATCH_PARENT, dp(52)));
        mode.setOnClickListener(v -> { if (this.actions != null) this.actions.chooseMode(); });
        equalizer.setOnClickListener(v -> { if (this.actions != null) this.actions.chooseEqualizer(); });
        speed.setOnClickListener(v -> { if (this.actions != null) this.actions.chooseSpeed(); });
        showLyrics(false);
    }

    public ImageView artworkView() { return artwork; }

    public void setSong(Song song) {
        if (released || song == null) return;
        if (!Objects.equals(songId, song.id)) {
            artwork.setImageDrawable(null);
            lyrics.setLyrics(LyricsDocument.empty());
            setProgress(0, (int) Math.min(Integer.MAX_VALUE, Math.max(0L, (long) song.duration * 1000L)));
        }
        songId = song.id;
        title.setText(nonBlank(song.title, "未命名歌曲"));
        String artistName = nonBlank(song.artist, "未知音乐人");
        artist.setText(song.album == null || Compat.isBlank(song.album) ? artistName : artistName + " · " + song.album);
        // The selected tab is deliberately preserved when the queue advances.
    }

    public void setPlayback(boolean playing, boolean loading) {
        if (released) return;
        toggle.setImageDrawable(new ControlIcon(playing ? Icon.PAUSE : Icon.PLAY, theme.ON_ACCENT));
        toggle.setContentDescription(playing ? "暂停" : "播放");
        heading.setText(loading ? "正在加载" : playing ? "正在播放" : "已暂停");
    }

    public void setProgress(int position, int duration) {
        if (released || userSeeking) return;
        int safeDuration = Math.max(0, duration);
        seek.setMax(Math.max(1, safeDuration));
        seek.setProgress(Math.max(0, Math.min(position, safeDuration)));
        elapsed.setText(formatTime(Math.max(0, Math.min(position, safeDuration))));
        total.setText(formatTime(safeDuration));
    }

    public void setMode(String value) {
        if (released) return;
        String label = nonBlank(value, "顺序播放");
        mode.setText(label);
        mode.setContentDescription("选择播放模式，当前" + label);
    }

    public void setLyrics(LyricsDocument document) {
        if (!released) lyrics.setLyrics(document == null ? LyricsDocument.empty() : document);
    }

    public void setActiveLyricLine(int index) { if (!released) lyrics.setActiveLine(index); }

    public void release() {
        released = true;
        actions = null;
        userSeeking = false;
        seek.setOnSeekBarChangeListener(null);
        lyrics.release();
    }

    private void showLyrics(boolean show) {
        if (released) return;
        artStage.setVisibility(show ? GONE : VISIBLE);
        lyrics.setVisibility(show ? VISIBLE : GONE);
        styleTab(coverTab, !show);
        styleTab(lyricsTab, show);
        if (show) lyrics.resumeFollowing();
    }

    @Override protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int availableHeight = MeasureSpec.getSize(heightMeasureSpec);
        boolean compact = availableHeight > 0 && availableHeight < dp(660);
        int newMode = compact ? 1 : 0;
        if (layoutMode != newMode) {
            layoutMode = newMode;
            setPadding(dp(compact ? 18 : 26), dp(compact ? 2 : 10), dp(compact ? 18 : 26), dp(compact ? 4 : 12));
            title.setTextSize(compact ? 23 : 28);
            songInfo.getLayoutParams().height = Math.max(dp(compact ? 58 : 72),
                    (int) Math.ceil(title.getPaint().getFontSpacing() + artist.getPaint().getFontSpacing()) + dp(10));
            controls.getLayoutParams().height = dp(compact ? 80 : 96);
            tools.getLayoutParams().height = dp(compact ? 48 : 52);
            toggle.getLayoutParams().height = dp(compact ? 64 : 76);
            toggle.getLayoutParams().width = dp(compact ? 64 : 76);
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec);
    }

    private TextView tab(String text, String description) {
        TextView view = label(text, 13, theme.MUTED, true);
        view.setGravity(Gravity.CENTER);
        view.setContentDescription(description);
        view.setMinHeight(dp(48));
        view.setFocusable(true);
        return view;
    }

    private void styleTab(TextView view, boolean selected) {
        view.setSelected(selected);
        view.setTextColor(selected ? theme.ON_ACCENT : theme.MUTED);
        view.setBackground(ripple(selected ? theme.ACCENT : Color.TRANSPARENT, 26));
    }

    private TextView tool(String text, String description) {
        TextView view = label(text, 12, theme.MUTED, false);
        view.setGravity(Gravity.CENTER);
        view.setSingleLine(true);
        view.setEllipsize(TextUtils.TruncateAt.END);
        view.setContentDescription(description);
        view.setBackground(ripple(Color.TRANSPARENT, 16));
        view.setMinHeight(dp(48));
        view.setFocusable(true);
        return view;
    }

    private TextView label(String text, float size, int color, boolean bold) {
        TextView view = new TextView(getContext());
        view.setText(text);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setFontFeatureSettings("kern");
        view.setIncludeFontPadding(false);
        view.setTypeface(Typeface.create("sans-serif", bold ? Typeface.BOLD : Typeface.NORMAL));
        return view;
    }

    private ImageButton iconButton(Icon icon, int color, String description, boolean filled) {
        ImageButton view = new ImageButton(getContext());
        view.setImageDrawable(new ControlIcon(icon, color));
        view.setScaleType(ImageView.ScaleType.CENTER);
        view.setContentDescription(description);
        view.setBackground(ripple(filled ? theme.ACCENT : Color.TRANSPARENT, 100));
        view.setPadding(0, 0, 0, 0);
        view.setMinimumWidth(dp(48));
        view.setMinimumHeight(dp(48));
        return view;
    }

    private LinearLayout row() {
        LinearLayout view = new LinearLayout(getContext());
        view.setOrientation(HORIZONTAL);
        view.setGravity(Gravity.CENTER_VERTICAL);
        return view;
    }

    private GradientDrawable round(int color, float radius) {
        GradientDrawable result = new GradientDrawable();
        result.setColor(color);
        result.setCornerRadius(dp(radius));
        return result;
    }

    private Drawable ripple(int color, float radius) {
        return new RippleDrawable(ColorStateList.valueOf(theme.dark ? 0x28B5E7C0 : 0x1C144626), round(color, radius), round(Color.WHITE, radius));
    }

    private int dp(float value) { return MusicTheme.dp(getContext(), value); }

    private static String nonBlank(String value, String fallback) {
        return value == null || Compat.isBlank(value) ? fallback : value;
    }

    private static String formatTime(int milliseconds) {
        int seconds = Math.max(0, milliseconds) / 1000;
        return String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60);
    }

    private final class ArtworkStage extends FrameLayout {
        ArtworkStage(Context context) { super(context); }
        @Override protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int size = Math.max(0, Math.min(dp(400), Math.min(
                    MeasureSpec.getSize(widthMeasureSpec) - dp(8),
                    MeasureSpec.getSize(heightMeasureSpec) - dp(24))));
            if (getChildCount() > 0) {
                getChildAt(0).getLayoutParams().width = size;
                getChildAt(0).getLayoutParams().height = size;
            }
            super.onMeasure(widthMeasureSpec, heightMeasureSpec);
        }
    }

    private enum Icon { COLLAPSE, MORE, PREVIOUS, NEXT, PLAY, PAUSE }

    private final class ControlIcon extends Drawable {
        private final Icon icon;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        ControlIcon(Icon icon, int color) { this.icon = icon; paint.setColor(color); }
        @Override public int getIntrinsicWidth() { return dp(icon == Icon.PLAY || icon == Icon.PAUSE ? 34 : 28); }
        @Override public int getIntrinsicHeight() { return getIntrinsicWidth(); }
        @Override public void draw(Canvas canvas) {
            Rect bounds = getBounds();
            canvas.save();
            canvas.translate(bounds.left, bounds.top);
            canvas.scale(bounds.width() / 24f, bounds.height() / 24f);
            paint.setStyle(Paint.Style.FILL);
            switch (icon) {
                case PLAY:
                    path.reset(); path.moveTo(8, 4); path.lineTo(20, 12); path.lineTo(8, 20); path.close();
                    canvas.drawPath(path, paint); break;
                case PAUSE:
                    canvas.drawRoundRect(6, 5, 10, 19, 1, 1, paint);
                    canvas.drawRoundRect(14, 5, 18, 19, 1, 1, paint); break;
                case PREVIOUS:
                case NEXT:
                    if (icon == Icon.PREVIOUS) { canvas.translate(24, 0); canvas.scale(-1, 1); }
                    path.reset(); path.moveTo(5, 5); path.lineTo(16, 12); path.lineTo(5, 19); path.close();
                    canvas.drawPath(path, paint);
                    canvas.drawRoundRect(17, 5, 20, 19, 0.8f, 0.8f, paint); break;
                case MORE:
                    for (int i = 0; i < 3; i++) canvas.drawCircle(5 + i * 7, 12, 1.7f, paint);
                    break;
                case COLLAPSE:
                    paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(1.8f);
                    paint.setStrokeCap(Paint.Cap.ROUND); paint.setStrokeJoin(Paint.Join.ROUND);
                    path.reset(); path.moveTo(5, 9); path.lineTo(12, 16); path.lineTo(19, 9);
                    canvas.drawPath(path, paint); break;
            }
            canvas.restore();
        }
        @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); invalidateSelf(); }
        @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); invalidateSelf(); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    /** Intentional empty-cover design that remains visible until an image arrives. */
    private final class PlaceholderArtwork extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        @Override public void draw(Canvas canvas) {
            Rect b = getBounds();
            float width = b.width();
            float cx = b.exactCenterX();
            float cy = b.exactCenterY() - width * 0.03f;
            paint.setColor(theme.SURFACE);
            paint.setStyle(Paint.Style.FILL);
            canvas.drawRect(b, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(Math.max(1, width / 350f));
            paint.setColor(theme.STROKE);
            for (int i = 0; i < 5; i++) canvas.drawCircle(cx, cy, width * (0.24f + i * 0.035f), paint);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(theme.ACCENT);
            for (int i = 0; i < 5; i++) {
                float barHeight = width * (i == 2 ? 0.19f : i % 2 == 0 ? 0.075f : 0.13f);
                float left = cx + (i - 2) * width * 0.045f - width * 0.009f;
                canvas.drawRoundRect(left, cy - barHeight / 2, left + width * 0.018f,
                        cy + barHeight / 2, width * 0.009f, width * 0.009f, paint);
            }
            paint.setColor(theme.MUTED);
            paint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            paint.setTextAlign(Paint.Align.CENTER);
            paint.setTextSize(width * 0.03f);
            canvas.drawText("G E R B E E", cx, b.top + width * 0.88f, paint);
        }
        @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); invalidateSelf(); }
        @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); invalidateSelf(); }
        @Override public int getOpacity() { return PixelFormat.OPAQUE; }
    }
}
