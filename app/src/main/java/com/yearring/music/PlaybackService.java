package com.yearring.music;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.media.MediaMetadata;
import android.media.audiofx.Equalizer;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Binder;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcelable;
import android.view.KeyEvent;

import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.exoplayer.ExoPlayer;

import java.security.SecureRandom;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class PlaybackService extends Service {
    public interface Listener {
        void onTrackChanged(Song song);
        void onPlaybackChanged(boolean playing, boolean loading);
        void onProgress(int position, int duration);
        void onModeChanged(String mode);
        void onLyricsLoaded(LyricsDocument lyrics);
        void onLyricLineChanged(int index, String text);
        void onPlaybackError(String message);
    }

    public final class LocalBinder extends Binder {
        PlaybackService service() {
            return PlaybackService.this;
        }
    }

    private static final String CHANNEL_ID = "year_ring_playback";
    private static final int NOTIFICATION_ID = 4107;
    private static final String ACTION_TOGGLE = "com.yearring.music.TOGGLE";
    private static final String ACTION_NEXT = "com.yearring.music.NEXT";
    private static final String ACTION_PREVIOUS = "com.yearring.music.PREVIOUS";
    private static final int RANDOM_HISTORY_LIMIT = 20;
    private static final String PREFS_AUDIO = "gerbee_audio_settings";
    private static final String KEY_EQ_PRESET = "equalizer_preset";
    private static final String KEY_EQ_CUSTOM = "equalizer_custom";
    private static final String KEY_SPEED = "playback_speed";
    private static final String[] EQUALIZER_PRESETS = {"关闭", "人声突出", "低音增强", "清亮", "柔和", "手动设置"};
    private static final String[] CUSTOM_EQUALIZER_BANDS = {"低音", "中低音", "人声", "高音", "空气感"};
    private static final float[] PLAYBACK_SPEED_PRESETS = {0.75f, 1.0f, 1.25f, 1.5f, 2.0f};

    private final LocalBinder binder = new LocalBinder();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final List<Song> sequenceQueue = new ArrayList<>();
    private final List<Song> randomDeck = new ArrayList<>();
    private final List<Listener> listeners = new ArrayList<>();
    private final Deque<String> randomHistory = new ArrayDeque<>();
    private final RandomPlaybackHistory playbackHistory = new RandomPlaybackHistory(200);
    private final int[] customEqualizerLevels = {0, 0, 0, 0, 0};
    private final SecureRandom random = new SecureRandom();
    private final ExecutorService radioExecutor = Executors.newSingleThreadExecutor();
    private final ExecutorService lyricsExecutor = Executors.newSingleThreadExecutor();
    private final LyricsFetcher lyricsFetcher = new LyricsFetcher();
    private ExoPlayer player;
    private SubsonicClient client;
    private Song currentSong;
    private int sequenceIndex = -1;
    private boolean loading;
    private boolean compatibilityFallback;
    /** False after a terminal playback error: the 500 ms ticker must not recreate the notification. */
    private boolean foregroundActive;
    private Mode mode = Mode.SEQUENTIAL;
    private Integer radioFromYear;
    private Integer radioToYear;
    private String radioGenre;
    private Song genreSeed;
    private List<Song> genrePool;
    private boolean radioRequestPending;
    private String streamOverrideUrl;
    private LyricsDocument currentLyrics = LyricsDocument.empty();
    private int currentLyricIndex = -1;
    private String currentLyricText = "";
    private MediaSession mediaSession;
    private PlaybackMediaSessionCallback mediaSessionCallback;
    private final MediaQueueProjection mediaQueueProjection = new MediaQueueProjection();
    private MediaQueueProjection.Snapshot publishedQueue;
    private PlaybackState publishedPlaybackState;
    private long sequenceQueueRevision;
    private long diagnosticSelectionCount;
    private String diagnosticPlaybackState = "";
    private int radioGeneration;
    private Equalizer equalizer;
    private int equalizerPresetIndex;
    private float playbackSpeed = 1f;

    private enum Mode {
        SEQUENTIAL,
        RANDOM_ALL,
        RANDOM_YEAR,
        RANDOM_GENRE
    }

    private final Runnable progressTask = new Runnable() {
        @Override
        public void run() {
            if (player != null) {
                long duration = player.getDuration();
                notifyProgress(
                        safeInt(player.getCurrentPosition()),
                        duration == C.TIME_UNSET ? 0 : safeInt(duration)
                );
                updateLyricLine(player.getCurrentPosition());
            }
            handler.postDelayed(this, 500);
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        MediaDiagnostics.record("service", "created");
        loadAudioSettings();
        createNotificationChannel();
        createMediaSession();
        handler.post(progressTask);
    }

    @Override
    public IBinder onBind(Intent intent) {
        return binder;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && intent.getAction() != null) {
            switch (intent.getAction()) {
                case ACTION_TOGGLE -> toggle();
                case ACTION_NEXT -> next();
                case ACTION_PREVIOUS -> previous();
                case Intent.ACTION_MEDIA_BUTTON -> {
                    Parcelable event = intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT);
                    if (event instanceof KeyEvent keyEvent) {
                        MediaDiagnostics.recordKey("service", keyEvent, "unknown");
                        boolean forwarded = mediaSession.getController().dispatchMediaButtonEvent(keyEvent);
                        MediaDiagnostics.record("service", "key_forwarded=" + forwarded);
                    }
                }
                default -> {
                }
            }
        }
        return START_NOT_STICKY;
    }

    public void setClient(SubsonicClient client) {
        if (this.client != client) {
            cancelRadioRequest();
            genrePool = null;
        }
        this.client = client;
    }

    /**
     * Stops playback and forgets everything that belongs to the current server. Used when the user
     * switches servers, so the old credentials and metadata do not linger in memory.
     */
    public void stopAndClear() {
        cancelRadioRequest();
        handler.removeCallbacks(progressTask);
        releasePlayer();
        foregroundActive = false;
        try {
            stopForeground(STOP_FOREGROUND_REMOVE);
        } catch (RuntimeException ignored) {
        }
        stopSelf();
        sequenceQueue.clear();
        sequenceIndex = -1;
        currentSong = null;
        currentLyrics = LyricsDocument.empty();
        currentLyricText = "";
        client = null;
        streamOverrideUrl = null;
        notifyPlayback();
        notifyLyricsLoaded();
    }

    public void addListener(Listener listener) {
        if (!listeners.contains(listener)) listeners.add(listener);
        Song current = current();
        if (current != null) listener.onTrackChanged(current);
        listener.onPlaybackChanged(isPlaying(), loading);
        listener.onModeChanged(modeLabel());
        listener.onLyricsLoaded(currentLyrics);
        listener.onLyricLineChanged(currentLyricIndex, currentLyricText);
    }

    public void removeListener(Listener listener) {
        listeners.remove(listener);
    }

    public Song current() {
        return currentSong;
    }

    public boolean isPlaying() {
        return player != null && player.isPlaying();
    }

    public void playQueue(List<Song> songs, int index) {
        if (songs == null || songs.isEmpty() || client == null) return;
        cancelRadioRequest();
        playbackHistory.reset(null);
        mode = Mode.SEQUENTIAL;
        streamOverrideUrl = null;
        radioFromYear = null;
        radioToYear = null;
        radioGenre = null;
        resetRandomDeck();
        sequenceQueueRevision++;
        sequenceQueue.clear();
        sequenceQueue.addAll(songs);
        sequenceIndex = Math.max(0, Math.min(index, sequenceQueue.size() - 1));
        currentSong = sequenceQueue.get(sequenceIndex);
        notifyMode();
        prepareCurrent();
    }

    public void playRadio(
            Song seed,
            List<Song> source,
            int sourceIndex,
            Integer fromYear,
            Integer toYear,
            String genre
    ) {
        if (seed == null || client == null) return;
        if (genre != null && !GenreRadioSelector.hasGenre(seed)) {
            notifyError("这首歌没有有效的风格标签，请先在音乐服务器补充标签");
            return;
        }
        cancelRadioRequest();
        if (source != null && !source.isEmpty()) {
            sequenceQueueRevision++;
            sequenceQueue.clear();
            sequenceQueue.addAll(source);
            sequenceIndex = Math.max(0, Math.min(sourceIndex, source.size() - 1));
        }
        radioFromYear = fromYear;
        radioToYear = toYear;
        radioGenre = genre;
        genreSeed = genre == null ? null : seed;
        genrePool = null;
        streamOverrideUrl = null;
        resetRandomDeck();
        mode = genre != null ? Mode.RANDOM_GENRE : Mode.RANDOM_YEAR;
        playbackHistory.reset(seed);
        currentSong = seed;
        rememberRandomSong(seed);
        notifyMode();
        prepareCurrent();
    }

    public void playPureRandomRadio() {
        if (client == null) return;
        cancelRadioRequest();
        enterRandomHistory();
        mode = Mode.RANDOM_ALL;
        streamOverrideUrl = null;
        radioFromYear = null;
        radioToYear = null;
        radioGenre = null;
        resetRandomDeck();
        notifyMode();
        if (currentSong == null) loadNextRadioSong();
    }

    public String modeLabel() {
        return switch (mode) {
            case SEQUENTIAL -> "顺序播放";
            case RANDOM_ALL -> "完全随机";
            case RANDOM_YEAR -> "年代随机";
            case RANDOM_GENRE -> "风格随机";
        };
    }

    public String modeDescription() {
        return mode == Mode.RANDOM_GENRE && genreSeed != null
                ? "风格 · " + GenreRadioSelector.description(genreSeed) : modeLabel();
    }

    public String[] equalizerPresetLabels() {
        return EQUALIZER_PRESETS.clone();
    }

    public int equalizerPresetIndex() {
        return equalizerPresetIndex;
    }

    public String equalizerPresetLabel() {
        return EQUALIZER_PRESETS[equalizerPresetIndex];
    }

    public void setEqualizerPreset(int index) {
        equalizerPresetIndex = Math.max(0, Math.min(index, EQUALIZER_PRESETS.length - 1));
        applyEqualizer();
        saveAudioSettings();
    }

    public boolean isCustomEqualizerPreset(int index) {
        return index == EQUALIZER_PRESETS.length - 1;
    }

    public int customEqualizerPresetIndex() {
        return EQUALIZER_PRESETS.length - 1;
    }

    public String[] customEqualizerBandLabels() {
        return CUSTOM_EQUALIZER_BANDS.clone();
    }

    public int[] customEqualizerLevels() {
        return customEqualizerLevels.clone();
    }

    public void useCustomEqualizer() {
        equalizerPresetIndex = customEqualizerPresetIndex();
        applyEqualizer();
        saveAudioSettings();
    }

    public void setCustomEqualizerBand(int bandIndex, int level) {
        if (bandIndex < 0 || bandIndex >= customEqualizerLevels.length) return;
        customEqualizerLevels[bandIndex] = Math.max(-10, Math.min(10, level));
        equalizerPresetIndex = customEqualizerPresetIndex();
        applyEqualizer();
        saveAudioSettings();
    }

    public void setCustomEqualizerLevels(int[] levels) {
        if (levels == null) return;
        for (int i = 0; i < customEqualizerLevels.length && i < levels.length; i++) {
            customEqualizerLevels[i] = Math.max(-10, Math.min(10, levels[i]));
        }
        equalizerPresetIndex = customEqualizerPresetIndex();
        applyEqualizer();
        saveAudioSettings();
    }

    public float[] playbackSpeedPresets() {
        return PLAYBACK_SPEED_PRESETS.clone();
    }

    public float playbackSpeed() {
        return playbackSpeed;
    }

    public String playbackSpeedLabel() {
        return String.format(java.util.Locale.US, "%.2fx", playbackSpeed).replace(".00", ".0");
    }

    public void setPlaybackSpeed(float speed) {
        playbackSpeed = Math.max(0.5f, Math.min(speed, 2.5f));
        if (player != null) player.setPlaybackSpeed(playbackSpeed);
        saveAudioSettings();
        updateMediaSession();
    }

    public void switchToSequential() {
        cancelRadioRequest();
        playbackHistory.reset(null);
        mode = Mode.SEQUENTIAL;
        streamOverrideUrl = null;
        resetRandomDeck();
        int located = findInSequence(currentSong);
        if (located >= 0) sequenceIndex = located;
        notifyMode();
        updateNotification();
        if (located < 0 && client != null) {
            final int requestGeneration = radioGeneration;
            final SubsonicClient requestedClient = client;
            sequenceQueueRevision++;
            sequenceQueue.clear();
            sequenceIndex = -1;
            radioExecutor.execute(() -> {
                List<Song> allSongs;
                try {
                    allSongs = requestedClient.allSongs();
                } catch (Exception error) {
                    // Loading the queue failed: keep whatever was queued before instead of leaving
                    // an empty sequence that makes next()/previous() dead for the rest of the run.
                    MediaDiagnostics.record("playback", "sequential load failed");
                    return;
                }
                final List<Song> loaded = allSongs;
                handler.post(() -> {
                    if (requestGeneration != radioGeneration || client != requestedClient
                            || mode != Mode.SEQUENTIAL) return;
                    sequenceQueueRevision++;
                    sequenceQueue.clear();
                    sequenceQueue.addAll(loaded);
                    int index = findInSequence(currentSong);
                    sequenceIndex = index >= 0 ? index : 0;
                    updateMediaSession();
                });
            });
        }
    }

    public void switchToPureRandom() {
        cancelRadioRequest();
        enterRandomHistory();
        mode = Mode.RANDOM_ALL;
        streamOverrideUrl = null;
        radioFromYear = null;
        radioToYear = null;
        radioGenre = null;
        resetRandomDeck();
        notifyMode();
        updateNotification();
        if (currentSong == null) loadNextRadioSong();
    }

    public void switchToRadio(Integer fromYear, Integer toYear, String genre) {
        if (genre != null && !GenreRadioSelector.hasGenre(currentSong)) {
            notifyError("当前歌曲没有有效的风格标签，请先在音乐服务器补充标签");
            return;
        }
        cancelRadioRequest();
        enterRandomHistory();
        radioFromYear = fromYear;
        radioToYear = toYear;
        radioGenre = genre;
        genreSeed = genre == null ? null : currentSong;
        genrePool = null;
        streamOverrideUrl = null;
        resetRandomDeck();
        mode = genre != null ? Mode.RANDOM_GENRE : Mode.RANDOM_YEAR;
        notifyMode();
        updateNotification();
    }

    public void switchToGenreRadio(Song seed) {
        if (seed == null || currentSong == null || !seed.id.equals(currentSong.id)
                || !GenreRadioSelector.hasGenre(seed)) return;
        cancelRadioRequest();
        enterRandomHistory();
        radioFromYear = null;
        radioToYear = null;
        radioGenre = seed.genre;
        genreSeed = seed;
        genrePool = null;
        streamOverrideUrl = null;
        resetRandomDeck();
        mode = Mode.RANDOM_GENRE;
        rememberRandomSong(currentSong);
        notifyMode();
        updateNotification();
    }

    private void cancelRadioRequest() {
        radioGeneration++;
        radioRequestPending = false;
    }

    private void enterRandomHistory() {
        if (mode == Mode.SEQUENTIAL) playbackHistory.reset(currentSong);
        else {
            playbackHistory.record(currentSong);
            playbackHistory.discardForward();
        }
    }

    public void toggle() {
        if (player != null && player.getPlayWhenReady()) pause();
        else play();
    }

    private void play() {
        MediaDiagnostics.record("playback", "play player=" + (player != null));
        if (player == null) {
            if (current() != null) prepareCurrent();
            return;
        }
        player.play();
        notifyPlayback();
        updateNotification();
    }

    private void pause() {
        cancelRadioRequest();
        MediaDiagnostics.record("playback", "pause player=" + (player != null));
        if (player != null) player.pause();
        notifyPlayback();
        updateNotification();
    }

    public void next() {
        MediaDiagnostics.record("playback", "next mode=" + mode + " loading=" + loading);
        if (mode != Mode.SEQUENTIAL) {
            playbackHistory.record(currentSong);
            Song forward = playbackHistory.next();
            if (forward != null) {
                cancelRadioRequest();
                currentSong = forward;
                prepareCurrent();
                return;
            }
            loadNextRadioSong();
            return;
        }
        if (sequenceQueue.isEmpty()) {
            MediaDiagnostics.record("playback", "next blocked=queue_empty");
            return;
        }
        sequenceIndex = (sequenceIndex + 1) % sequenceQueue.size();
        currentSong = sequenceQueue.get(sequenceIndex);
        prepareCurrent();
    }

    public void previous() {
        MediaDiagnostics.record("playback", "previous mode=" + mode + " loading=" + loading);
        if (mode != Mode.SEQUENTIAL) {
            cancelRadioRequest();
            playbackHistory.record(currentSong);
            Song previous = playbackHistory.previous();
            if (previous != null) {
                currentSong = previous;
                prepareCurrent();
            } else {
                MediaDiagnostics.record("playback", "previous blocked=history_start");
            }
            return;
        }
        if (sequenceQueue.isEmpty()) {
            MediaDiagnostics.record("playback", "previous blocked=queue_empty");
            return;
        }
        sequenceIndex = (sequenceIndex - 1 + sequenceQueue.size()) % sequenceQueue.size();
        currentSong = sequenceQueue.get(sequenceIndex);
        prepareCurrent();
    }

    private void skipToQueueItem(long id) {
        int index = publishedQueue == null ? -1 : publishedQueue.indexForId(id);
        if (mode != Mode.SEQUENTIAL || index < 0 || index >= sequenceQueue.size()) {
            MediaDiagnostics.record("playback", "queue_item ignored=unavailable id=" + id);
            return;
        }
        cancelRadioRequest();
        sequenceIndex = index;
        currentSong = sequenceQueue.get(index);
        MediaDiagnostics.record("playback", "queue_item selected index=" + index);
        prepareCurrent();
    }

    private void loadNextRadioSong() {
        if (client == null || loading || radioRequestPending) {
            MediaDiagnostics.record("playback", "radio_next blocked="
                    + (client == null ? "client_missing" : radioRequestPending ? "query_pending" : "loading"));
            return;
        }
        if (mode == Mode.RANDOM_ALL) {
            loadNextDeckSong();
            return;
        }
        final Mode requestedMode = mode;
        final SubsonicClient requestedClient = client;
        final Song anchor = genreSeed;
        final Song current = currentSong;
        final Song comparison = anchor != null && current != null && anchor.id.equals(current.id) ? anchor : current;
        final Integer fromYear = radioFromYear;
        final Integer toYear = radioToYear;
        final List<Song> cachedPool = genrePool;
        final List<String> recentHistory = new ArrayList<>(randomHistory);
        if (requestedMode == Mode.RANDOM_GENRE && !GenreRadioSelector.hasGenre(anchor)) {
            notifyError("当前歌曲没有有效的风格标签，请先在音乐服务器补充标签");
            return;
        }
        final int requestGeneration = ++radioGeneration;
        radioRequestPending = true;
        // Keep the current song playing while metadata is fetched. A query never owns
        // the player's loading or play/pause state, so cancellation cannot restart it.
        radioExecutor.execute(() -> {
            try {
                List<Song> candidates;
                if (requestedMode == Mode.RANDOM_GENRE) {
                    candidates = cachedPool != null ? cachedPool
                            : GenreRadioSelector.matchingSongs(anchor, requestedClient.allSongs());
                } else {
                    candidates = requestedClient.randomSongs(40, fromYear, toYear, null);
                }
                final List<Song> resolved = candidates;
                final Song genreSelection = requestedMode == Mode.RANDOM_GENRE
                        ? GenreRadioSelector.select(anchor, comparison, resolved, recentHistory, random) : null;
                handler.post(() -> {
                    if (requestGeneration != radioGeneration || mode != requestedMode) return;
                    radioRequestPending = false;
                    if (requestedMode == Mode.RANDOM_GENRE) genrePool = resolved;
                    Song nextSong = requestedMode == Mode.RANDOM_GENRE
                            ? genreSelection
                            : selectRandomCandidate(resolved, current);
                    if (nextSong == null) {
                        notifyError(requestedMode == Mode.RANDOM_GENRE
                                ? "没有找到与当前歌曲同风格的其他歌曲（" + GenreRadioSelector.description(anchor)
                                    + "）。请补充曲库风格标签，或手动选择完全随机。"
                                : "当前随机条件下没有找到其他歌曲");
                        return;
                    }
                    currentSong = nextSong;
                    rememberRandomSong(nextSong);
                    prepareCurrent();
                });
            } catch (Exception error) {
                handler.post(() -> {
                    if (requestGeneration != radioGeneration || mode != requestedMode) return;
                    radioRequestPending = false;
                    notifyError(error.getMessage() == null ? "随机选歌失败" : error.getMessage());
                });
            }
        });
    }

    private void loadNextDeckSong() {
        if (client == null || loading || radioRequestPending) return;
        final int requestGeneration = ++radioGeneration;
        final SubsonicClient requestedClient = client;
        radioRequestPending = true;
        radioExecutor.execute(() -> {
            try {
                List<Song> allSongs = requestedClient.allSongs();
                handler.post(() -> {
                    if (requestGeneration != radioGeneration || mode != Mode.RANDOM_ALL) return;
                    radioRequestPending = false;
                    Song nextSong = drawFromRandomDeck(allSongs, currentSong);
                    if (nextSong == null) {
                        notifyError("曲库里还没有可以随机播放的歌曲");
                        return;
                    }
                    currentSong = nextSong;
                    prepareCurrent();
                });
            } catch (Exception error) {
                handler.post(() -> {
                    if (requestGeneration != radioGeneration || mode != Mode.RANDOM_ALL) return;
                    radioRequestPending = false;
                    notifyError(error.getMessage() == null ? "随机选歌失败" : error.getMessage());
                });
            }
        });
    }

    public void seekTo(int position) {
        if (player != null) {
            player.seekTo(Math.max(0, position));
            updateLyricLine(player.getCurrentPosition());
            updateMediaSession();
        }
    }

    private void prepareCurrent() {
        Song song = currentSong;
        if (mode != Mode.SEQUENTIAL) {
            playbackHistory.record(song);
            rememberRandomSong(song);
        }
        if (song == null || client == null) {
            MediaDiagnostics.record("playback", "prepare blocked="
                    + (song == null ? "song_missing" : "client_missing"));
            return;
        }
        releasePlayer();
        compatibilityFallback = false;
        loading = true;
        currentLyrics = LyricsDocument.empty();
        currentLyricIndex = -1;
        currentLyricText = "";
        notifyLyricsLoaded();
        notifyTrack(song);
        notifyPlayback();
        updateNotification();
        if (streamOverrideUrl == null) {
            loadLyrics(song);
            prepareUrl(song, client.streamUrl(song), false);
        } else {
            prepareUrl(song, streamOverrideUrl, false);
        }
    }

    private void prepareUrl(Song song, String url, boolean fallback) {
        releasePlayer();
        foregroundActive = true; // a new media item re-arms the notification/ticker
        player = new ExoPlayer.Builder(this).build();
        player.setAudioAttributes(
                new AudioAttributes.Builder()
                        .setUsage(C.USAGE_MEDIA)
                        .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                        .build(),
                true
        );
        MediaItem.Builder item = new MediaItem.Builder().setUri(url);
        String mimeType = mimeType(song, fallback);
        if (mimeType != null) item.setMimeType(mimeType);
        player.setMediaItem(item.build());
        player.setPlaybackSpeed(playbackSpeed);
        player.addListener(new Player.Listener() {
            @Override
            public void onPlaybackStateChanged(int state) {
                if (state == Player.STATE_READY) {
                    loading = false;
                    applyEqualizer();
                    notifyPlayback();
                    updateNotification();
                } else if (state == Player.STATE_BUFFERING) {
                    loading = true;
                    notifyPlayback();
                } else if (state == Player.STATE_ENDED) {
                    if (streamOverrideUrl == null) client.scrobble(song.id, true);
                    next();
                }
            }

            @Override
            public void onIsPlayingChanged(boolean isPlaying) {
                notifyPlayback();
                updateNotification();
            }

            @Override
            public void onPlayWhenReadyChanged(boolean playWhenReady, int reason) {
                notifyPlayback();
                updateNotification();
            }

            @Override
            public void onPlayerError(PlaybackException error) {
                MediaDiagnostics.record("player", "errorCode=" + error.errorCode);
                if (streamOverrideUrl != null) {
                    loading = false;
                    notifyPlayback();
                    notifyError("电台播放失败，可能是该电台暂时不可用");
                    releasePlayer();
                    foregroundActive = false;
                    stopForeground(STOP_FOREGROUND_REMOVE);
                    return;
                }
                if (!compatibilityFallback) {
                    compatibilityFallback = true;
                    loading = true;
                    notifyPlayback();
                    prepareUrl(song, client.compatibleStreamUrl(song), true);
                    return;
                }
                loading = false;
                notifyPlayback();
                notifyError("原始无损流和兼容转码都无法播放，请检查服务器转码设置");
                releasePlayer();
                foregroundActive = false;
                stopForeground(STOP_FOREGROUND_REMOVE);
            }
        });
        player.prepare();
        player.play();
        applyEqualizer();
        if (streamOverrideUrl == null) client.scrobble(song.id, false);
    }

    private void updateNotification() {
        // Once a terminal error has taken the service out of the foreground, the periodic ticker
        // must not call startForeground() again and resurrect the notification.
        if (!foregroundActive) return;
        Song song = current();
        if (song == null) return;
        Intent openApp = new Intent(this, MainActivity.class);
        PendingIntent content = PendingIntent.getActivity(
                this,
                0,
                openApp,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );
        Notification.Action previous = action("上一首", ACTION_PREVIOUS, 1);
        Notification.Action toggle = action(isPlaying() ? "暂停" : "播放", ACTION_TOGGLE, 2);
        Notification.Action next = action("下一首", ACTION_NEXT, 3);
        Notification notification = new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_note)
                .setContentTitle(song.title)
                .setContentText(Compat.isBlank(currentLyricText) ? song.artist : currentLyricText)
                .setSubText(modeLabel())
                .setContentIntent(content)
                .setOngoing(isPlaying())
                .setOnlyAlertOnce(true)
                .setCategory(Notification.CATEGORY_TRANSPORT)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .addAction(previous)
                .addAction(toggle)
                .addAction(next)
                .setStyle(new Notification.MediaStyle()
                        .setMediaSession(mediaSession.getSessionToken())
                        .setShowActionsInCompactView(0, 1, 2))
                .build();
        try {
            startForeground(NOTIFICATION_ID, notification);
            foregroundActive = true;
        } catch (RuntimeException ignored) {
            // e.g. ForegroundServiceStartNotAllowedException while backgrounded.
            foregroundActive = false;
        }
    }

    private Notification.Action action(String title, String action, int requestCode) {
        Intent intent = new Intent(this, PlaybackService.class).setAction(action);
        PendingIntent pending = PendingIntent.getService(
                this,
                requestCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );
        return new Notification.Action.Builder(R.drawable.ic_stat_note, title, pending).build();
    }

    private void createNotificationChannel() {
        NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notification_channel),
                NotificationManager.IMPORTANCE_LOW
        );
        channel.setDescription("显示当前播放歌曲和播放控制");
        getSystemService(NotificationManager.class).createNotificationChannel(channel);
    }

    private void notifyTrack(Song song) {
        MediaDiagnostics.record("playback", "track_selected sequence=" + (++diagnosticSelectionCount)
                + " index=" + sequenceIndex + " mode=" + mode);
        for (Listener listener : new ArrayList<>(listeners)) listener.onTrackChanged(song);
    }

    private void notifyPlayback() {
        updateMediaSession();
        boolean playing = isPlaying();
        for (Listener listener : new ArrayList<>(listeners)) listener.onPlaybackChanged(playing, loading);
    }

    private void notifyProgress(int position, int duration) {
        for (Listener listener : new ArrayList<>(listeners)) listener.onProgress(position, duration);
    }

    private void notifyMode() {
        String label = modeLabel();
        for (Listener listener : new ArrayList<>(listeners)) listener.onModeChanged(label);
        updateMediaSession();
    }

    private void loadLyrics(Song song) {
        lyricsExecutor.execute(() -> {
            LyricsDocument document = LyricsDocument.empty();
            try {
                document = client.lyricsDocument(song);
            } catch (Throwable ignored) {
                // Lyrics are optional: hostile server data must never crash playback.
            }
            if (document.isEmpty()) {
                try {
                    document = lyricsFetcher.fetch(song);
                } catch (Exception ignored) {
                }
            }
            LyricsDocument result = document;
            handler.post(() -> {
                if (currentSong == null || !currentSong.id.equals(song.id)) return;
                currentLyrics = result;
                currentLyricIndex = -1;
                currentLyricText = "";
                notifyLyricsLoaded();
                if (player != null) updateLyricLine(player.getCurrentPosition());
            });
        });
    }

    private void updateLyricLine(long positionMs) {
        int index = currentLyrics.lineIndexAt(positionMs);
        if (index == currentLyricIndex) return;
        currentLyricIndex = index;
        currentLyricText = index >= 0 ? currentLyrics.lines.get(index).text : "";
        for (Listener listener : new ArrayList<>(listeners)) {
            listener.onLyricLineChanged(index, currentLyricText);
        }
        updateNotification();
    }

    private void notifyLyricsLoaded() {
        for (Listener listener : new ArrayList<>(listeners)) listener.onLyricsLoaded(currentLyrics);
    }

    private void createMediaSession() {
        mediaSession = new MediaSession(this, "GerbeePlayback");
        // Explicit flags/local routing also support vendor Bluetooth media stacks.
        mediaSession.setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS
                | MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS);
        mediaSession.setPlaybackToLocal(new android.media.AudioAttributes.Builder()
                .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC)
                .build());
        mediaSession.setSessionActivity(PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE));
        ComponentName receiver = new ComponentName(this, MediaButtonReceiver.class);
        if (Build.VERSION.SDK_INT >= 31) {
            mediaSession.setMediaButtonBroadcastReceiver(receiver);
        } else {
            // The system fills EXTRA_KEY_EVENT into this explicit PendingIntent.
            mediaSession.setMediaButtonReceiver(PendingIntent.getBroadcast(this, 4,
                    new Intent(Intent.ACTION_MEDIA_BUTTON).setComponent(receiver),
                    PendingIntent.FLAG_UPDATE_CURRENT));
        }
        mediaSessionCallback = new PlaybackMediaSessionCallback(new PlaybackMediaSessionCallback.Controls() {
            @Override
            public void play() {
                PlaybackService.this.play();
            }

            @Override
            public void pause() {
                PlaybackService.this.pause();
            }

            @Override
            public void stop() {
                PlaybackService.this.pause();
                PlaybackService.this.seekTo(0);
            }

            @Override
            public void next() {
                PlaybackService.this.next();
            }

            @Override
            public void previous() {
                PlaybackService.this.previous();
            }

            @Override
            public void seekTo(long pos) {
                PlaybackService.this.seekTo(safeInt(pos));
            }

            @Override
            public void skipToQueueItem(long id) {
                PlaybackService.this.skipToQueueItem(id);
            }

            @Override
            public String controllerPackage() {
                if (Build.VERSION.SDK_INT >= 28) {
                    try {
                        return mediaSession.getCurrentControllerInfo().getPackageName();
                    } catch (IllegalStateException ignored) {
                        // Direct service/UI calls have no remote controller context.
                    }
                }
                return "unknown";
            }
        });
        mediaSession.setCallback(mediaSessionCallback, handler);
        MediaButtonReceiver.attach(mediaSession);
        updateMediaSession();
    }

    private void updateMediaSession() {
        if (mediaSession == null) return;
        Song song = currentSong;
        MediaQueueProjection.Snapshot queue = mediaQueueProjection.update(sequenceQueue,
                sequenceQueueRevision, sequenceIndex, song, mode == Mode.SEQUENTIAL);
        if (queue != publishedQueue) {
            mediaSession.setQueue(queue.items);
            mediaSession.setQueueTitle("Gerbee随身听 · " + modeLabel());
            publishedQueue = queue;
            MediaDiagnostics.record("session", "queue_published size=" + queue.items.size()
                    + " activeId=" + queue.activeId + " trackNumber=" + queue.trackNumber);
        }
        if (song != null) {
            mediaSession.setMetadata(new MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_MEDIA_ID, queue.mediaId)
                    .putString(MediaMetadata.METADATA_KEY_TITLE, song.title)
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, song.artist)
                    .putString(MediaMetadata.METADATA_KEY_ALBUM, song.album)
                    .putString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE, song.title)
                    .putString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE, song.artist)
                    .putLong(MediaMetadata.METADATA_KEY_TRACK_NUMBER, queue.trackNumber)
                    .putLong(MediaMetadata.METADATA_KEY_NUM_TRACKS, queue.totalTracks)
                    .putLong(MediaMetadata.METADATA_KEY_DURATION, Math.max(0, song.duration) * 1000L)
                    .build());
        }
        long actions = PlaybackState.ACTION_PLAY
                | PlaybackState.ACTION_PAUSE
                | PlaybackState.ACTION_PLAY_PAUSE
                | PlaybackState.ACTION_SKIP_TO_NEXT
                | PlaybackState.ACTION_SKIP_TO_PREVIOUS
                | PlaybackState.ACTION_FAST_FORWARD
                | PlaybackState.ACTION_REWIND
                | PlaybackState.ACTION_STOP
                | PlaybackState.ACTION_SEEK_TO;
        if (mode == Mode.SEQUENTIAL && queue.indexForId(queue.activeId) >= 0) {
            actions |= PlaybackState.ACTION_SKIP_TO_QUEUE_ITEM;
        }
        int state = song == null ? PlaybackState.STATE_NONE : loading
                ? PlaybackState.STATE_BUFFERING
                : (isPlaying() ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED);
        long position = player == null ? 0 : player.getCurrentPosition();
        publishedPlaybackState = new PlaybackState.Builder()
                .setActions(actions)
                .setActiveQueueItemId(queue.activeId)
                .setState(state, position, isPlaying() ? playbackSpeed : 0f)
                .build();
        mediaSession.setPlaybackState(publishedPlaybackState);
        // Opening the library alone must not take media buttons from another app.
        mediaSession.setActive(song != null);
        String diagnosticState = "state=" + state + " active=" + mediaSession.isActive()
                + " loading=" + loading + " playWhenReady="
                + (player != null && player.getPlayWhenReady()) + " playing=" + isPlaying();
        if (!diagnosticState.equals(diagnosticPlaybackState)) {
            diagnosticPlaybackState = diagnosticState;
            MediaDiagnostics.record("session", diagnosticState);
        }
    }

    public String getMediaDiagnostics() {
        StringBuilder report = new StringBuilder("当前播放快照（不含歌名、服务器或登录信息）\n");
        report.append("service=running sessionActive=").append(mediaSession != null && mediaSession.isActive())
                .append("\nmode=").append(mode).append(" loading=").append(loading)
                .append(" clientConfigured=").append(client != null)
                .append("\nsequenceQueueSize=").append(sequenceQueue.size())
                .append(" queueIndex=").append(sequenceIndex)
                .append(" selectionCount=").append(diagnosticSelectionCount).append('\n');
        if (player != null) {
            report.append("playerState=").append(player.getPlaybackState())
                    .append(" playWhenReady=").append(player.getPlayWhenReady())
                    .append(" isPlaying=").append(player.isPlaying()).append('\n');
        } else report.append("player=none\n");
        if (publishedPlaybackState != null) {
            report.append("appPublishedState=").append(publishedPlaybackState.getState())
                    .append(" actions=").append(publishedPlaybackState.getActions())
                    .append(" activeQueueItemId=").append(publishedPlaybackState.getActiveQueueItemId()).append('\n');
        }
        if (mediaSession != null) {
            try {
                android.media.session.MediaController controller = mediaSession.getController();
                PlaybackState systemState = controller.getPlaybackState();
                MediaMetadata metadata = controller.getMetadata();
                List<MediaSession.QueueItem> queue = controller.getQueue();
                report.append("systemSessionFlags=").append(controller.getFlags())
                        .append(" systemState=").append(systemState == null ? "none" : systemState.getState())
                        .append(" systemQueueSize=").append(queue == null ? 0 : queue.size())
                        .append("\nsystemTitlePresent=").append(metadata != null && metadata.containsKey(MediaMetadata.METADATA_KEY_TITLE))
                        .append(" systemMediaIdPresent=").append(metadata != null && metadata.containsKey(MediaMetadata.METADATA_KEY_MEDIA_ID))
                        .append('\n');
            } catch (RuntimeException error) {
                report.append("systemSnapshot=unavailable ").append(error.getClass().getSimpleName()).append('\n');
            }
        }
        return report.append("\n").append(MediaDiagnostics.report()).toString();
    }

    private int findInSequence(Song song) {
        if (song == null) return -1;
        for (int i = 0; i < sequenceQueue.size(); i++) {
            if (sequenceQueue.get(i).id.equals(song.id)) return i;
        }
        return -1;
    }

    private Song selectRandomCandidate(List<Song> candidates, Song current) {
        if (candidates == null || candidates.isEmpty()) return null;
        List<Song> preferred = new ArrayList<>();
        List<Song> fallback = new ArrayList<>();
        for (Song candidate : candidates) {
            if (candidate == null || Compat.isBlank(candidate.id)) continue;
            if (current != null && candidate.id.equals(current.id)) continue;
            fallback.add(candidate);
            if (!randomHistory.contains(candidate.id)) preferred.add(candidate);
        }
        List<Song> pool = preferred.isEmpty() ? fallback : preferred;
        if (pool.isEmpty()) return null;
        return pool.get(random.nextInt(pool.size()));
    }

    private Song drawFromRandomDeck(List<Song> allSongs, Song current) {
        if (allSongs == null || allSongs.isEmpty()) return null;
        if (randomDeck.isEmpty()) rebuildRandomDeck(allSongs, current);
        if (randomDeck.isEmpty() && current != null && allSongs.size() == 1) return current;
        if (randomDeck.isEmpty()) return null;
        return randomDeck.remove(randomDeck.size() - 1);
    }

    private void rebuildRandomDeck(List<Song> allSongs, Song current) {
        randomDeck.clear();
        for (Song song : allSongs) {
            if (song == null || Compat.isBlank(song.id)) continue;
            if (current != null && song.id.equals(current.id) && allSongs.size() > 1) continue;
            boolean exists = false;
            for (Song cached : randomDeck) {
                if (cached.id.equals(song.id)) {
                    exists = true;
                    break;
                }
            }
            if (!exists) randomDeck.add(song);
        }
        Collections.shuffle(randomDeck, random);
    }

    private void resetRandomDeck() {
        randomDeck.clear();
    }

    private void rememberRandomSong(Song song) {
        if (song == null || Compat.isBlank(song.id)) return;
        if (mode == Mode.SEQUENTIAL) return;
        randomHistory.remove(song.id);
        randomHistory.addLast(song.id);
        while (randomHistory.size() > RANDOM_HISTORY_LIMIT) randomHistory.removeFirst();
    }

    private void notifyError(String message) {
        for (Listener listener : new ArrayList<>(listeners)) listener.onPlaybackError(message);
    }

    private void applyEqualizer() {
        if (equalizerPresetIndex <= 0) {
            releaseEqualizer();
            return;
        }
        if (player == null) return;
        if (equalizer == null) {
            attachEqualizer();
            return;
        }
        applyEqualizerBands();
    }

    @androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
    private void attachEqualizer() {
        if (player == null || equalizerPresetIndex <= 0) return;
        int sessionId = player.getAudioSessionId();
        if (sessionId == C.AUDIO_SESSION_ID_UNSET) return;
        releaseEqualizer();
        try {
            equalizer = new Equalizer(0, sessionId);
            equalizer.setEnabled(true);
            applyEqualizerBands();
        } catch (RuntimeException error) {
            releaseEqualizer();
        }
    }

    private void applyEqualizerBands() {
        if (equalizer == null) return;
        try {
            short bands = equalizer.getNumberOfBands();
            short[] range = equalizer.getBandLevelRange();
            short min = range[0];
            short max = range[1];
            for (short band = 0; band < bands; band++) {
                int hz = equalizer.getCenterFreq(band) / 1000;
                equalizer.setBandLevel(band, clampLevel(targetEqualizerLevel(hz), min, max));
            }
            equalizer.setEnabled(true);
        } catch (RuntimeException error) {
            releaseEqualizer();
        }
    }

    private int targetEqualizerLevel(int hz) {
        return switch (equalizerPresetIndex) {
            case 1 -> {
                if (hz < 250) yield -150;
                if (hz >= 600 && hz <= 4000) yield 550;
                if (hz > 4000) yield 100;
                yield 0;
            }
            case 2 -> {
                if (hz < 250) yield 650;
                if (hz < 500) yield 300;
                if (hz > 5000) yield -150;
                yield 0;
            }
            case 3 -> {
                if (hz >= 4000) yield 450;
                if (hz >= 1000 && hz <= 3000) yield 150;
                if (hz < 200) yield -100;
                yield 0;
            }
            case 4 -> {
                if (hz < 250) yield 150;
                if (hz >= 500 && hz <= 3000) yield 100;
                if (hz >= 5000) yield -300;
                yield 0;
            }
            case 5 -> customEqualizerLevelForFrequency(hz) * 100;
            default -> 0;
        };
    }

    private int customEqualizerLevelForFrequency(int hz) {
        if (hz < 160) return customEqualizerLevels[0];
        if (hz < 600) return customEqualizerLevels[1];
        if (hz < 2500) return customEqualizerLevels[2];
        if (hz < 6000) return customEqualizerLevels[3];
        return customEqualizerLevels[4];
    }

    private short clampLevel(int value, short min, short max) {
        return (short) Math.max(min, Math.min(max, value));
    }

    private void releaseEqualizer() {
        if (equalizer == null) return;
        try {
            equalizer.setEnabled(false);
            equalizer.release();
        } catch (RuntimeException ignored) {
        }
        equalizer = null;
    }

    private void loadAudioSettings() {
        try {
            equalizerPresetIndex = getSharedPreferences(PREFS_AUDIO, MODE_PRIVATE)
                    .getInt(KEY_EQ_PRESET, 0);
            equalizerPresetIndex = Math.max(0, Math.min(equalizerPresetIndex, EQUALIZER_PRESETS.length - 1));
            playbackSpeed = getSharedPreferences(PREFS_AUDIO, MODE_PRIVATE)
                    .getFloat(KEY_SPEED, 1f);
            playbackSpeed = Math.max(0.5f, Math.min(playbackSpeed, 2.5f));
            String raw = getSharedPreferences(PREFS_AUDIO, MODE_PRIVATE)
                    .getString(KEY_EQ_CUSTOM, "");
            if (raw != null && !Compat.isBlank(raw)) {
                String[] parts = raw.split(",");
                for (int i = 0; i < customEqualizerLevels.length && i < parts.length; i++) {
                    customEqualizerLevels[i] = Math.max(-10, Math.min(10, Integer.parseInt(parts[i].trim())));
                }
            }
        } catch (RuntimeException ignored) {
            equalizerPresetIndex = 0;
            playbackSpeed = 1f;
        }
    }

    private void saveAudioSettings() {
        StringBuilder custom = new StringBuilder();
        for (int i = 0; i < customEqualizerLevels.length; i++) {
            if (i > 0) custom.append(',');
            custom.append(customEqualizerLevels[i]);
        }
        getSharedPreferences(PREFS_AUDIO, MODE_PRIVATE)
                .edit()
                .putInt(KEY_EQ_PRESET, equalizerPresetIndex)
                .putString(KEY_EQ_CUSTOM, custom.toString())
                .putFloat(KEY_SPEED, playbackSpeed)
                .apply();
    }

    private void releasePlayer() {
        releaseEqualizer();
        if (player != null) {
            player.release();
            player = null;
        }
    }

    private String mimeType(Song song, boolean fallback) {
        if (fallback) return MimeTypes.AUDIO_MPEG;
        if ("flac".equalsIgnoreCase(song.suffix)) return MimeTypes.AUDIO_FLAC;
        if ("mp3".equalsIgnoreCase(song.suffix)) return MimeTypes.AUDIO_MPEG;
        if ("m4a".equalsIgnoreCase(song.suffix) || "aac".equalsIgnoreCase(song.suffix)) {
            return MimeTypes.AUDIO_MP4;
        }
        if ("ogg".equalsIgnoreCase(song.suffix) || "opus".equalsIgnoreCase(song.suffix)) {
            return MimeTypes.AUDIO_OGG;
        }
        return song.contentType == null || Compat.isBlank(song.contentType) ? null : song.contentType;
    }

    private int safeInt(long value) {
        return (int) Math.max(0, Math.min(Integer.MAX_VALUE, value));
    }

    @Override
    public void onDestroy() {
        cancelRadioRequest();
        MediaDiagnostics.record("service", "destroyed");
        handler.removeCallbacks(progressTask);
        radioExecutor.shutdownNow();
        lyricsExecutor.shutdownNow();
        if (mediaSession != null) {
            MediaButtonReceiver.detach(mediaSession);
            mediaSession.setActive(false);
            mediaSession.release();
        }
        releasePlayer();
        super.onDestroy();
    }
}
