package com.yearring.music;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.ComponentName;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.MediaStore;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.SeekBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.Charset;
import java.text.Collator;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

public final class MainActivity extends Activity implements PlaybackService.Listener {
    private MusicTheme.Palette theme;
    private int PAPER, CARD, INK, MUTED, ACCENT, DEEP;
    private static final String ALPHABET_INDEX_TAG = "alphabet_index_bar";
    private static final char[] ALPHABET_INDEX = "ABCDEFGHIJKLMNOPQRSTUVWXYZ#".toCharArray();
    private static final int[] PINYIN_AREA_CODES = {
            1601, 1637, 1833, 2078, 2274, 2302, 2433, 2594, 2787, 3106,
            3212, 3472, 3635, 3722, 3730, 3858, 4027, 4086, 4390, 4558,
            4684, 4925, 5249, 5600
    };
    private static final char[] PINYIN_LETTERS = {
            'A', 'B', 'C', 'D', 'E', 'F', 'G', 'H', 'J', 'K', 'L', 'M',
            'N', 'O', 'P', 'Q', 'R', 'S', 'T', 'W', 'X', 'Y', 'Z'
    };

    private enum SongSortMode {
        ADDED_DESC,
        ADDED_ASC,
        ARTIST_ASC,
        TITLE_ASC,
        ALBUM_ASC,
        YEAR_DESC,
        YEAR_ASC
    }

    private enum LibrarySection {
        ALL_SONGS,
        FOLDERS,
        PLAYLISTS,
        ARTISTS,
        ALBUMS,
        SEARCH
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newFixedThreadPool(5);
    private final Collator chineseCollator = Collator.getInstance(Locale.CHINA);
    private CredentialStore credentials;
    private FavoriteStore favorites;
    private ImageLoader images;
    private ServerConfig config;
    private SubsonicClient client;
    private PlaybackService playback;
    private boolean bound;
    private FrameLayout root;
    private LinearLayout shell;
    private FrameLayout content;
    private LinearLayout miniPlayer;
    private ImageView miniCover;
    private TextView miniTitle;
    private TextView miniSubtitle;
    private ImageView miniToggle;
    private int activeTab;
    private List<Song> visibleSongs = new ArrayList<>();
    private Dialog playerDialog;
    private boolean restorePlayer;
    private NowPlayingView nowPlayingView;
    private LyricsDocument currentLyrics = LyricsDocument.empty();
    private int currentLyricLineIndex = -1;
    private boolean lastLoading;
    private int lastPosition;
    private int lastDuration;
    private String displayedSongId = "";
    private SongSortMode songSortMode = SongSortMode.ADDED_DESC;
    private LibrarySection activeLibrarySection = LibrarySection.ALL_SONGS;
    private int browserGeneration;
    private static final int REQ_INSTALL_PERMISSION = 2001;
    private static final int REQ_PICK_WALLPAPER = 2002;
    private final AppUpdater updater = new AppUpdater();
    private Dialog updateProgressDialog;
    private Dialog supportAuthorDialog;
    private AtomicBoolean activeUpdateCancel;
    private File pendingInstallApk;

    private final ServiceConnection connection = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder service) {
            playback = ((PlaybackService.LocalBinder) service).service();
            bound = true;
            playback.addListener(MainActivity.this);
            if (client != null) playback.setClient(client);
            if (restorePlayer) {
                restorePlayer = false;
                main.post(() -> { if (!isDestroyed()) openPlayer(); });
            }
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            bound = false;
            playback = null;
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        theme = MusicTheme.palette(this);
        PAPER = theme.BG;
        CARD = theme.SURFACE;
        INK = theme.TEXT;
        MUTED = theme.MUTED;
        ACCENT = theme.ACCENT;
        DEEP = theme.SURFACE_HIGH;
        setTheme(MusicTheme.themeResId(this));
        super.onCreate(savedInstanceState);
        if (savedInstanceState != null) {
            activeTab = savedInstanceState.getInt("active_tab", 0);
            restorePlayer = savedInstanceState.getBoolean("player_open", false);
        }
        credentials = new CredentialStore(this);
        favorites = new FavoriteStore(this);
        config = credentials.load();
        images = new ImageLoader(config.baseUrl);
        root = new FrameLayout(this);
        MusicTheme.applyRootBackground(root);
        setContentView(root);
        MusicTheme.applyWindow(getWindow(), root);
        bindService(new Intent(this, PlaybackService.class), connection, Context.BIND_AUTO_CREATE);
        requestNotificationPermission();
        if (config.isComplete()) {
            setClient(config);
            showMain();
        } else {
            showLogin();
        }
    }

    private void requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 701);
        }
    }

    private void setClient(ServerConfig serverConfig) {
        config = serverConfig;
        client = new SubsonicClient(serverConfig);
        if (images != null) images.shutdown();
        images = new ImageLoader(serverConfig.baseUrl);
        if (playback != null) playback.setClient(client);
    }

    private void showLogin() {
        root.removeAllViews();
        ScrollView scroll = new ScrollView(this);
        LinearLayout page = column(24);
        page.setPadding(dp(28), dp(54), dp(28), dp(34));
        scroll.addView(page, matchWrap());
        root.addView(scroll, match());

        ImageView mark = new ImageView(this);
        mark.setImageResource(R.drawable.gerbee_g_logo);
        mark.setScaleType(ImageView.ScaleType.CENTER_CROP);
        mark.setClipToOutline(true);
        mark.setBackground(round(ACCENT, 28));
        page.addView(mark, size(dp(96), dp(96)));
        addTopMargin(mark, 8);

        TextView title = text("Gerbee随身听", 34, INK, Typeface.BOLD);
        page.addView(title, wrap());
        addTopMargin(title, 28);
        TextView intro = text("连接你的 Subsonic / OpenSubsonic 音乐服务器", 17, MUTED, Typeface.NORMAL);
        page.addView(intro, wrap());
        addTopMargin(intro, 8);

        LinearLayout card = column(14);
        card.setPadding(dp(20), dp(22), dp(20), dp(22));
        card.setBackground(round(CARD, 28));
        page.addView(card, matchWrap());
        addTopMargin(card, 32);

        EditText server = field("服务器地址，例如 https://music.example.com");
        server.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        server.setText(config.baseUrl);
        card.addView(server, matchHeight(58));

        EditText username = field("用户名");
        username.setText(config.username);
        card.addView(username, matchHeight(58));
        addTopMargin(username, 12);

        EditText secret = field("密码");
        secret.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        secret.setText(config.secret);
        card.addView(secret, matchHeight(58));
        addTopMargin(secret, 12);

        CheckBox apiKey = new CheckBox(this);
        apiKey.setText("使用 API Key（Navidrome 等支持时可选）");
        apiKey.setTextSize(15);
        apiKey.setTextColor(INK);
        apiKey.setChecked(config.apiKey);
        card.addView(apiKey, matchWrap());
        addTopMargin(apiKey, 10);
        apiKey.setOnCheckedChangeListener((button, checked) -> {
            username.setEnabled(!checked);
            secret.setHint(checked ? "API Key" : "密码");
        });
        username.setEnabled(!apiKey.isChecked());

        TextView privacy = text("登录信息只保存在本机，并使用 Android 系统密钥加密。", 13, MUTED, Typeface.NORMAL);
        card.addView(privacy, matchWrap());
        addTopMargin(privacy, 8);

        Button connect = primaryButton("连接服务器");
        page.addView(connect, matchHeight(58));
        addTopMargin(connect, 20);
        connect.setOnClickListener(view -> {
            ServerConfig candidate = new ServerConfig(
                    server.getText().toString(),
                    username.getText().toString(),
                    secret.getText().toString(),
                    apiKey.isChecked()
            );
            if (!candidate.isComplete()) {
                toast("请填写完整的服务器信息");
                return;
            }
            connect.setEnabled(false);
            connect.setText("正在连接…");
            io.execute(() -> {
                try {
                    SubsonicClient test = new SubsonicClient(candidate);
                    test.ping();
                    boolean saved = credentials.save(candidate);
                    main.post(() -> {
                        setClient(candidate);
                        connect.setEnabled(true);
                        if (!saved) {
                            message("无法保存登录信息",
                                    "已连接到服务器，但本机安全存储不可用，下次启动需要重新登录。");
                        }
                        showMain();
                    });
                } catch (Exception error) {
                    main.post(() -> {
                        connect.setEnabled(true);
                        connect.setText("连接服务器");
                        message("连接失败", readableError(error));
                    });
                }
            });
        });

        TextView note = text("支持 Subsonic、Navidrome、OpenSubsonic 兼容服务。HTTP 地址也能连接，但推荐使用 HTTPS。", 14, MUTED, Typeface.NORMAL);
        note.setGravity(Gravity.CENTER);
        page.addView(note, matchWrap());
        addTopMargin(note, 18);
    }

    private void showMain() {
        root.removeAllViews();
        if (favorites.isCorrupt()) {
            // The damaged payload was copied aside and favourite writes are blocked; tell the user
            // instead of silently showing an empty list (which used to be overwritten for good).
            message("收藏数据无法读取",
                    "本机收藏数据已损坏。原始内容已备份到应用设置中，收藏写入已暂停，"
                            + "请更新或重新安装后再试。");
        }
        shell = column(0);
        root.addView(shell, match());
        content = new FrameLayout(this);
        shell.addView(content, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        buildMiniPlayer();
        LinearLayout nav = row(0);
        nav.setGravity(Gravity.CENTER);
        nav.setPadding(dp(12), dp(6), dp(12), dp(4));
        nav.setBackgroundColor(theme.customWallpaper
                ? Color.argb(theme.dark ? 178 : 196, Color.red(PAPER), Color.green(PAPER), Color.blue(PAPER))
                : PAPER);
        shell.addView(nav, matchHeight(72));
        String[] labels = {"发现", "曲库", "收藏", "设置"};
        MusicIcon.Kind[] icons = {MusicIcon.Kind.DISCOVER, MusicIcon.Kind.LIBRARY,
                MusicIcon.Kind.HEART, MusicIcon.Kind.SETTINGS};
        for (int i = 0; i < labels.length; i++) {
            int tab = i;
            boolean selected = i == activeTab;
            LinearLayout item = column(0);
            item.setGravity(Gravity.CENTER);
            item.setBackground(MusicTheme.ripple(this, Color.TRANSPARENT, 18));
            item.setContentDescription(labels[i]);
            item.setSelected(selected);
            ImageView icon = new ImageView(this);
            icon.setImageDrawable(new MusicIcon(icons[i], selected ? ACCENT : MUTED, dp(22)));
            icon.setBackground(round(selected ? DEEP : Color.TRANSPARENT, 16));
            icon.setPadding(dp(16), dp(5), dp(16), dp(5));
            item.addView(icon, size(dp(56), dp(32)));
            TextView label = text(labels[i], 11, selected ? ACCENT : MUTED,
                    selected ? Typeface.BOLD : Typeface.NORMAL);
            item.addView(label, wrap());
            nav.addView(item, new LinearLayout.LayoutParams(0, dp(60), 1f));
            item.setOnClickListener(view -> { activeTab = tab; showMain(); });
        }
        renderTab();
        if (playback != null && playback.current() != null) {
            onTrackChanged(playback.current());
            onPlaybackChanged(playback.isPlaying(), lastLoading);
        } else miniPlayer.setVisibility(View.GONE);
    }

    private void buildMiniPlayer() {
        miniPlayer = row(0);
        miniPlayer.setGravity(Gravity.CENTER_VERTICAL);
        miniPlayer.setPadding(dp(8), dp(8), dp(4), dp(8));
        miniPlayer.setBackground(MusicTheme.ripple(this, DEEP, 20));
        LinearLayout.LayoutParams miniParams = matchHeight(68);
        miniParams.setMargins(dp(16), dp(6), dp(16), 0);
        shell.addView(miniPlayer, miniParams);
        miniPlayer.setVisibility(View.GONE);
        FrameLayout art = artworkFrame(48);
        miniCover = artworkImage();
        art.addView(miniCover, match());
        miniPlayer.addView(art, size(dp(48), dp(48)));
        LinearLayout meta = column(0);
        miniTitle = text("未播放", 14, INK, Typeface.BOLD);
        miniTitle.setSingleLine(true);
        miniSubtitle = text("", 12, MUTED, Typeface.NORMAL);
        miniSubtitle.setSingleLine(true);
        meta.addView(miniTitle, matchWrap());
        meta.addView(miniSubtitle, matchWrap());
        miniPlayer.addView(meta, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        addLeftMargin(meta, 12);
        miniToggle = iconButton(MusicIcon.Kind.PLAY, "播放");
        miniPlayer.addView(miniToggle, size(dp(48), dp(48)));
        miniToggle.setOnClickListener(view -> { if (playback != null) playback.toggle(); });
        ImageView next = iconButton(MusicIcon.Kind.NEXT, "下一首");
        miniPlayer.addView(next, size(dp(48), dp(48)));
        next.setOnClickListener(view -> { if (playback != null) playback.next(); });
        miniPlayer.setOnClickListener(view -> openPlayer());
    }

    private ImageView iconButton(MusicIcon.Kind kind, String description) {
        ImageView button = new ImageView(this);
        button.setImageDrawable(new MusicIcon(kind, INK, dp(24)));
        button.setScaleType(ImageView.ScaleType.CENTER);
        button.setBackground(MusicTheme.ripple(this, Color.TRANSPARENT, 24));
        button.setContentDescription(description);
        button.setFocusable(true);
        return button;
    }

    private void renderTab() {
        content.removeAllViews();
        switch (activeTab) {
            case 1 -> showLibrary();
            case 2 -> showFavorites();
            case 3 -> showSettings();
            default -> showDiscover();
        }
    }

    private void showDiscover() {
        ScrollView scroll = new ScrollView(this);
        scroll.setClipToPadding(false);
        LinearLayout page = page("发现好音乐", "GERBEE  /  你的私人音乐空间");
        scroll.addView(page, matchWrap());
        content.addView(scroll, match());
        addSearchBar(page, "歌曲、歌手或专辑", query ->
                runSongLoad("正在搜索…", () -> client.search(query), page, true));
        LinearLayout hero = row(12);
        hero.setGravity(Gravity.CENTER_VERTICAL);
        hero.setPadding(dp(22), dp(24), dp(18), dp(24));
        int[] heroColors = theme.customWallpaper
                ? (theme.dark ? new int[]{0xC228483D, 0xBA182C2C} : new int[]{0xCCDCF0DF, 0xCCE8F2E9})
                : (theme.dark ? new int[]{0xFF28483D, 0xFF182C2C} : new int[]{0xFFDCF0DF, 0xFFE8F2E9});
        GradientDrawable gradient = new GradientDrawable(GradientDrawable.Orientation.TL_BR, heroColors);
        gradient.setCornerRadius(dp(24));
        hero.setBackground(gradient);
        LinearLayout copy = column(0);
        copy.addView(text("为此刻，放一首歌", 22, INK, Typeface.BOLD), matchWrap());
        TextView detail = text("随机漫游你的音乐收藏", 13, theme.dark ? 0xFFADC4B7 : MUTED, Typeface.NORMAL);
        copy.addView(detail, matchWrap());
        addTopMargin(detail, 7);
        TextView action = text("开启随心听  →", 14, ACCENT, Typeface.BOLD);
        copy.addView(action, matchWrap());
        addTopMargin(action, 22);
        hero.addView(copy, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        ImageView disc = new ImageView(this);
        disc.setImageDrawable(new MusicIcon(MusicIcon.Kind.DISCOVER, ACCENT, dp(64)));
        hero.addView(disc, size(dp(64), dp(64)));
        hero.setContentDescription("开启随心听，随机播放曲库歌曲");
        hero.setOnClickListener(view -> {
            if (playback == null || client == null) { toast("播放服务正在启动，请稍后再试"); return; }
            startService(new Intent(this, PlaybackService.class));
            playback.setClient(client);
            if (playback.current() == null) playback.playPureRandomRadio();
            else { playback.switchToPureRandom(); playback.next(); }
        });
        page.addView(hero, matchWrap());
        addTopMargin(hero, 24);
        TextView recent = section("从曲库中发现");
        page.addView(recent, wrap());
        addTopMargin(recent, 28);
        runSongLoad("正在从你的曲库挑选…", () -> client.randomSongs(24, null, null, null), page, false);
    }

    private void showLibrary() {
        ScrollView scroll = new ScrollView(this);
        LinearLayout page = page("我的曲库", "按服务器文件夹、歌单、歌手或专辑浏览");
        scroll.addView(page, matchWrap());
        content.addView(scroll, match());

        LinearLayout browser = column(8);
        browser.setTag("library_browser");

        Button artists = secondaryButton("全部歌手");
        Button albums = secondaryButton("全部专辑");
        Button playlists = secondaryButton("服务器歌单");
        Button allSongs = secondaryButton("全部歌曲");
        Button folders = secondaryButton("音乐文件夹");
        playlists.setTag("lib_tab_playlists");
        folders.setTag("lib_tab_folders");

        Runnable refreshTabStyles = () -> {
            styleLibraryCategoryButton(artists, activeLibrarySection == LibrarySection.ARTISTS);
            styleLibraryCategoryButton(albums, activeLibrarySection == LibrarySection.ALBUMS);
            styleLibraryCategoryButton(playlists, activeLibrarySection == LibrarySection.PLAYLISTS);
            styleLibraryCategoryButton(allSongs, activeLibrarySection == LibrarySection.ALL_SONGS);
            styleLibraryCategoryButton(folders, activeLibrarySection == LibrarySection.FOLDERS);
        };

        addSearchBar(page, "输入关键词开始搜索", query -> {
            activeLibrarySection = LibrarySection.SEARCH;
            refreshTabStyles.run();
            runSongLoadInto("正在搜索…", () -> client.search(query), browser);
        });

        LinearLayout categories = row(10);
        categories.addView(artists, new LinearLayout.LayoutParams(0, dp(54), 1f));
        categories.addView(albums, new LinearLayout.LayoutParams(0, dp(54), 1f));
        categories.addView(playlists, new LinearLayout.LayoutParams(0, dp(54), 1f));
        page.addView(categories, matchHeight(58));
        addTopMargin(categories, 18);

        LinearLayout songFolders = row(10);
        songFolders.addView(allSongs, new LinearLayout.LayoutParams(0, dp(54), 1f));
        songFolders.addView(folders, new LinearLayout.LayoutParams(0, dp(54), 1f));
        page.addView(songFolders, matchHeight(58));
        addTopMargin(songFolders, 10);

        LinearLayout syncActions = row(10);
        Button refresh = secondaryButton("刷新当前页");
        Button scan = primaryButton("扫描新文件");
        syncActions.addView(refresh, new LinearLayout.LayoutParams(0, dp(54), 1f));
        syncActions.addView(scan, new LinearLayout.LayoutParams(0, dp(54), 1f));
        page.addView(syncActions, matchHeight(58));
        addTopMargin(syncActions, 10);

        page.addView(browser, matchWrap());
        addTopMargin(browser, 14);

        Runnable loadActiveSection = () -> {
            refreshTabStyles.run();
            switch (activeLibrarySection) {
                case FOLDERS -> loadMusicFoldersRoot(browser);
                case PLAYLISTS -> loadServerPlaylists(browser);
                case ARTISTS -> runLibraryLoad("正在加载全部歌手…", client::artists, browser, null);
                case ALBUMS -> runLibraryLoad("正在加载全部专辑…", client::allAlbums, browser, null);
                default -> {
                    activeLibrarySection = LibrarySection.ALL_SONGS;
                    refreshTabStyles.run();
                    runSongLoadInto("正在汇总全部歌曲…", client::allSongs, browser);
                }
            }
        };

        scan.setOnClickListener(view -> startServerScan(scan, browser, loadActiveSection));
        refresh.setOnClickListener(view -> loadActiveSection.run());

        artists.setOnClickListener(view -> {
            activeLibrarySection = LibrarySection.ARTISTS;
            loadActiveSection.run();
        });
        albums.setOnClickListener(view -> {
            activeLibrarySection = LibrarySection.ALBUMS;
            loadActiveSection.run();
        });
        playlists.setOnClickListener(view -> {
            activeLibrarySection = LibrarySection.PLAYLISTS;
            loadActiveSection.run();
        });
        folders.setOnClickListener(view -> {
            activeLibrarySection = LibrarySection.FOLDERS;
            loadActiveSection.run();
        });
        allSongs.setOnClickListener(view -> {
            activeLibrarySection = LibrarySection.ALL_SONGS;
            loadActiveSection.run();
        });

        TextView help = text("提示：点击「音乐文件夹」可按服务器文件夹独立浏览与播放；长按歌曲可单曲循环、加入收藏或加入服务器歌单。",
                14, MUTED, Typeface.NORMAL);
        help.setSingleLine(false);
        help.setMaxLines(3);
        page.addView(help, matchWrap());
        addTopMargin(help, 18);

        if (activeLibrarySection == LibrarySection.SEARCH) {
            activeLibrarySection = LibrarySection.ALL_SONGS;
        }
        loadActiveSection.run();
    }

    private void styleLibraryCategoryButton(Button button, boolean selected) {
        button.setSelected(selected);
        button.setTextColor(selected ? theme.ON_ACCENT : INK);
        button.setBackground(MusicTheme.ripple(this, selected ? ACCENT : CARD, 16));
    }

    private void startServerScan(Button button, LinearLayout refreshTarget, Runnable onCompleteReload) {
        button.setEnabled(false);
        button.setText("正在扫描新文件…");
        io.execute(() -> {
            try {
                SubsonicClient.ScanStatus status = client.startScan();
                main.post(() -> button.setText(status.scanning ? "服务器扫描中…" : "扫描请求已提交"));
                waitForScan(button, refreshTarget, onCompleteReload);
            } catch (Exception error) {
                main.post(() -> {
                    button.setEnabled(true);
                    button.setText("扫描新文件");
                    toast("当前账号无法启动扫描，已直接刷新当前视图");
                    onCompleteReload.run();
                });
            }
        });
    }

    private void waitForScan(Button button, LinearLayout refreshTarget, Runnable onCompleteReload) {
        io.execute(() -> {
            try {
                for (int i = 0; i < 120; i++) {
                    Thread.sleep(1500);
                    SubsonicClient.ScanStatus status = client.getScanStatus();
                    int count = status.count;
                    main.post(() -> button.setText(status.scanning
                            ? "服务器扫描中 · 已发现 " + count + " 项"
                            : "扫描完成，正在刷新"));
                    if (!status.scanning) break;
                }
                main.post(() -> {
                    button.setEnabled(true);
                    button.setText("扫描新文件");
                    onCompleteReload.run();
                    toast("服务器曲库已刷新");
                });
            } catch (Exception error) {
                main.post(() -> {
                    button.setEnabled(true);
                    button.setText("扫描新文件");
                    onCompleteReload.run();
                });
            }
        });
    }

    private interface LibraryTask {
        List<LibraryItem> run() throws Exception;
    }

    private void loadMusicFoldersRoot(LinearLayout target) {
        final int requestId = ++browserGeneration;
        removeAlphabetIndexBar();
        target.removeAllViews();
        target.addView(text("正在读取服务器音乐文件夹…", 15, MUTED, Typeface.NORMAL), matchWrap());
        io.execute(() -> {
            try {
                SubsonicClient.FolderView rootView = client.browseRootFolders();
                main.post(() -> {
                    if (isStaleBrowserRequest(requestId, target)) return;
                    List<SubsonicClient.FolderView> stack = new ArrayList<>();
                    stack.add(rootView);
                    renderFolderView(target, stack);
                });
            } catch (Exception error) {
                main.post(() -> {
                    if (isStaleBrowserRequest(requestId, target)) return;
                    showBrowserError(target, "加载文件夹失败：" + readableError(error),
                            () -> loadMusicFoldersRoot(target));
                });
            }
        });
    }

    private void openFolderEntry(
            LinearLayout target,
            List<SubsonicClient.FolderView> stack,
            SubsonicClient.FolderEntry entry
    ) {
        final int requestId = ++browserGeneration;
        removeAlphabetIndexBar();
        target.removeAllViews();
        target.addView(text("正在打开文件夹「" + entry.title + "」…", 15, MUTED, Typeface.NORMAL), matchWrap());
        io.execute(() -> {
            try {
                SubsonicClient.FolderView subView = client.openFolderEntry(entry);
                main.post(() -> {
                    if (isStaleBrowserRequest(requestId, target)) return;
                    stack.add(subView);
                    renderFolderView(target, stack);
                });
            } catch (Exception error) {
                main.post(() -> {
                    if (isStaleBrowserRequest(requestId, target)) return;
                    showBrowserError(target, "打开文件夹失败：" + readableError(error),
                            () -> renderFolderView(target, stack));
                });
            }
        });
    }

    private void renderFolderView(LinearLayout target, List<SubsonicClient.FolderView> stack) {
        removeAlphabetIndexBar();
        target.removeAllViews();
        if (stack.isEmpty()) return;
        SubsonicClient.FolderView current = stack.get(stack.size() - 1);

        // Breadcrumb & Back header
        LinearLayout header = row(10);
        header.setGravity(Gravity.CENTER_VERTICAL);
        if (stack.size() > 1) {
            Button back = smallButton("← 返回上级");
            back.setTag("folder_back");
            back.setOnClickListener(v -> {
                browserGeneration++;
                stack.remove(stack.size() - 1);
                renderFolderView(target, stack);
            });
            header.addView(back, size(dp(96), dp(40)));
        }
        StringBuilder pathTitle = new StringBuilder();
        for (int i = 0; i < stack.size(); i++) {
            if (i > 0) pathTitle.append(" / ");
            pathTitle.append(stack.get(i).title);
        }
        TextView breadcrumb = text(pathTitle.toString(), 15, INK, Typeface.BOLD);
        breadcrumb.setSingleLine(true);
        header.addView(breadcrumb, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        target.addView(header, matchWrap());

        if (Compat.isNotBlank(current.hint)) {
            TextView hintCard = text(current.hint, 13, MUTED, Typeface.NORMAL);
            hintCard.setSingleLine(false);
            hintCard.setMaxLines(6);
            hintCard.setPadding(dp(14), dp(12), dp(14), dp(12));
            hintCard.setBackground(round(CARD, 16));
            target.addView(hintCard, matchWrap());
            addTopMargin(hintCard, 8);
        }

        if (current.folders.isEmpty() && current.songs.isEmpty()) {
            TextView empty = text("该文件夹下暂时没有子文件夹或音乐文件", 15, MUTED, Typeface.NORMAL);
            empty.setPadding(dp(4), dp(24), dp(4), dp(24));
            target.addView(empty, matchWrap());
            return;
        }

        if (current.songs.isEmpty() && !current.recursiveSongs.isEmpty() && stack.size() > 1) {
            List<Song> allFolderSongs = favorites.apply(current.recursiveSongs);
            Button playRecursive = secondaryButton("播放此文件夹及子目录全部歌曲（" + allFolderSongs.size() + " 首）");
            playRecursive.setTextColor(ACCENT);
            playRecursive.setOnClickListener(v -> play(allFolderSongs, 0));
            target.addView(playRecursive, matchHeight(48));
            addTopMargin(playRecursive, 8);
        }

        for (SubsonicClient.FolderEntry folder : current.folders) {
            LinearLayout row = row(12);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(12), dp(9), dp(12), dp(9));
            row.setBackground(MusicTheme.ripple(this, CARD, 18));

            FrameLayout art = artworkFrame(52);
            TextView mark = text("夹", 20, ACCENT, Typeface.BOLD);
            mark.setGravity(Gravity.CENTER);
            art.addView(mark, match());
            ImageView cover = artworkImage();
            art.addView(cover, match());
            String coverUrl = client.coverUrl(folder.coverArt, 300);
            if (!Compat.isBlank(coverUrl)) images.load(coverUrl, cover);
            row.addView(art, size(dp(52), dp(52)));

            LinearLayout meta = column(0);
            TextView title = text(folder.title, 16, INK, Typeface.BOLD);
            title.setSingleLine(true);
            TextView subtitle = text(
                    Compat.isBlank(folder.subtitle) ? "音乐文件夹" : folder.subtitle,
                    13, MUTED, Typeface.NORMAL);
            subtitle.setSingleLine(true);
            meta.addView(title, matchWrap());
            meta.addView(subtitle, matchWrap());
            row.addView(meta, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            row.addView(text("›", 26, MUTED, Typeface.NORMAL), wrap());

            target.addView(row, matchHeight(70));
            addTopMargin(row, 6);
            row.setOnClickListener(v -> openFolderEntry(target, stack, folder));
        }

        if (!current.songs.isEmpty()) {
            List<Song> folderSongs = favorites.apply(current.songs);
            if (!current.folders.isEmpty()) {
                TextView songsHeader = text("当前文件夹内歌曲（" + folderSongs.size() + " 首）",
                        14, MUTED, Typeface.BOLD);
                target.addView(songsHeader, matchWrap());
                addTopMargin(songsHeader, 14);
            }
            LinearLayout songsContainer = column(8);
            target.addView(songsContainer, matchWrap());
            addTopMargin(songsContainer, 6);
            renderSongs(songsContainer, folderSongs, true);
        }
    }

    private void loadServerPlaylists(LinearLayout target) {
        final int requestId = ++browserGeneration;
        removeAlphabetIndexBar();
        target.removeAllViews();
        target.addView(text("正在读取服务器歌单…", 15, MUTED, Typeface.NORMAL), matchWrap());
        io.execute(() -> {
            try {
                List<LibraryItem> playlists = client.playlists();
                main.post(() -> {
                    if (isStaleBrowserRequest(requestId, target)) return;
                    renderServerPlaylists(target, playlists);
                });
            } catch (Exception error) {
                main.post(() -> {
                    if (isStaleBrowserRequest(requestId, target)) return;
                    showBrowserError(target, "加载服务器歌单失败：" + readableError(error),
                            () -> loadServerPlaylists(target));
                });
            }
        });
    }

    private void renderServerPlaylists(LinearLayout target, List<LibraryItem> playlists) {
        removeAlphabetIndexBar();
        target.removeAllViews();

        LinearLayout header = row(10);
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = text("服务器歌单（" + playlists.size() + "）", 15, INK, Typeface.BOLD);
        header.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button createBtn = smallButton("+ 新建歌单");
        createBtn.setTag("create_server_playlist");
        createBtn.setTextColor(ACCENT);
        createBtn.setOnClickListener(v -> promptCreateServerPlaylist(null, () -> loadServerPlaylists(target)));
        header.addView(createBtn, size(dp(96), dp(40)));
        target.addView(header, matchWrap());

        if (playlists.isEmpty()) {
            TextView empty = text("服务器上还没有歌单。\n可点击右上角「+ 新建歌单」创建，或在任意歌曲上长按选择「加入服务器歌单」。",
                    14, MUTED, Typeface.NORMAL);
            empty.setSingleLine(false);
            empty.setMaxLines(5);
            empty.setPadding(dp(16), dp(18), dp(16), dp(18));
            empty.setBackground(round(CARD, 18));
            target.addView(empty, matchWrap());
            addTopMargin(empty, 10);
            return;
        }

        for (LibraryItem item : playlists) {
            LinearLayout row = buildLibraryItemRow(item);
            row.setBackground(MusicTheme.ripple(this, CARD, 18));
            target.addView(row, matchHeight(72));
            addTopMargin(row, 6);
            row.setOnClickListener(v -> openServerPlaylist(item, target));
            row.setOnLongClickListener(v -> {
                showServerPlaylistMenu(item, target);
                return true;
            });
        }
    }

    private void openServerPlaylist(LibraryItem playlist, LinearLayout target) {
        final int requestId = ++browserGeneration;
        removeAlphabetIndexBar();
        target.removeAllViews();
        target.addView(text("正在加载歌单「" + playlist.title + "」…", 15, MUTED, Typeface.NORMAL), matchWrap());
        io.execute(() -> {
            try {
                List<Song> songs = favorites.apply(client.playlistSongs(playlist.id));
                main.post(() -> {
                    if (isStaleBrowserRequest(requestId, target)) return;
                    target.removeAllViews();
                    LinearLayout navHeader = row(10);
                    navHeader.setGravity(Gravity.CENTER_VERTICAL);
                    Button back = smallButton("← 返回歌单");
                    back.setOnClickListener(v -> loadServerPlaylists(target));
                    navHeader.addView(back, size(dp(96), dp(40)));
                    TextView heading = text(playlist.title + "（" + songs.size() + " 首）",
                            15, INK, Typeface.BOLD);
                    heading.setSingleLine(true);
                    navHeader.addView(heading, new LinearLayout.LayoutParams(
                            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                    target.addView(navHeader, matchWrap());

                    LinearLayout songBox = column(8);
                    target.addView(songBox, matchWrap());
                    addTopMargin(songBox, 8);
                    renderSongs(songBox, songs, false);
                });
            } catch (Exception error) {
                main.post(() -> {
                    if (isStaleBrowserRequest(requestId, target)) return;
                    showBrowserError(target, "加载歌单失败：" + readableError(error),
                            () -> loadServerPlaylists(target));
                });
            }
        });
    }

    private void showServerPlaylistMenu(LibraryItem playlist, LinearLayout target) {
        String[] actions = {"打开歌单", "重命名歌单", "删除服务器歌单"};
        new AlertDialog.Builder(this)
                .setTitle(playlist.title)
                .setItems(actions, (d, which) -> {
                    if (which == 0) {
                        openServerPlaylist(playlist, target);
                    } else if (which == 1) {
                        EditText input = field("歌单名称");
                        input.setText(playlist.title);
                        new AlertDialog.Builder(this)
                                .setTitle("重命名服务器歌单")
                                .setView(input)
                                .setNegativeButton("取消", null)
                                .setPositiveButton("保存", (rd, rw) -> {
                                    String name = input.getText().toString().trim();
                                    if (Compat.isBlank(name)) {
                                        toast("歌单名称不能为空");
                                        return;
                                    }
                                    io.execute(() -> {
                                        try {
                                            client.renamePlaylist(playlist.id, name);
                                            main.post(() -> {
                                                toast("歌单已重命名");
                                                loadServerPlaylists(target);
                                            });
                                        } catch (Exception err) {
                                            main.post(() -> message("重命名失败", readableError(err)));
                                        }
                                    });
                                })
                                .show();
                    } else if (which == 2) {
                        new AlertDialog.Builder(this)
                                .setTitle("删除服务器歌单？")
                                .setMessage("将从服务器删除歌单「" + playlist.title + "」（不会删除服务器上的音乐文件）。")
                                .setNegativeButton("取消", null)
                                .setPositiveButton("删除", (dd, dw) -> io.execute(() -> {
                                    try {
                                        client.deletePlaylist(playlist.id);
                                        main.post(() -> {
                                            toast("已删除歌单 " + playlist.title);
                                            loadServerPlaylists(target);
                                        });
                                    } catch (Exception err) {
                                        main.post(() -> message("删除歌单失败", readableError(err)));
                                    }
                                }))
                                .show();
                    }
                })
                .show();
    }

    private void promptCreateServerPlaylist(Song songToAdd, Runnable onCreated) {
        EditText input = field("输入新歌单名称");
        input.setSingleLine(true);
        new AlertDialog.Builder(this)
                .setTitle("新建服务器歌单")
                .setView(input)
                .setNegativeButton("取消", null)
                .setPositiveButton("创建", (d, w) -> {
                    String name = input.getText().toString().trim();
                    if (Compat.isBlank(name)) {
                        toast("请输入歌单名称");
                        return;
                    }
                    io.execute(() -> {
                        try {
                            client.createPlaylist(name, songToAdd == null ? null : songToAdd.id);
                            main.post(() -> {
                                if (isDestroyed() || isFinishing()) return;
                                toast(songToAdd == null
                                        ? ("已创建服务器歌单「" + name + "」")
                                        : ("已创建歌单「" + name + "」并加入歌曲"));
                                if (onCreated != null) onCreated.run();
                            });
                        } catch (Exception error) {
                            main.post(() -> {
                                if (!isDestroyed() && !isFinishing()) {
                                    message("创建服务器歌单失败", readableError(error));
                                }
                            });
                        }
                    });
                })
                .show();
    }

    private void showServerPlaylistPicker(Song song) {
        if (client == null) return;
        toast("正在读取服务器歌单…");
        io.execute(() -> {
            try {
                List<LibraryItem> playlists = client.playlists();
                main.post(() -> {
                    if (isDestroyed() || isFinishing()) return;
                    String[] labels = new String[playlists.size() + 1];
                    labels[0] = "+ 新建服务器歌单并加入";
                    for (int i = 0; i < playlists.size(); i++) {
                        labels[i + 1] = playlists.get(i).title + "（" + playlists.get(i).subtitle + "）";
                    }
                    new AlertDialog.Builder(this)
                            .setTitle("加入服务器歌单")
                            .setItems(labels, (d, which) -> {
                                if (which == 0) {
                                    promptCreateServerPlaylist(song, null);
                                    return;
                                }
                                LibraryItem chosen = playlists.get(which - 1);
                                io.execute(() -> {
                                    try {
                                        client.addSongToPlaylist(chosen.id, song.id);
                                        main.post(() -> toast("已加入服务器歌单「" + chosen.title + "」"));
                                    } catch (Exception error) {
                                        main.post(() -> message("加入歌单失败", readableError(error)));
                                    }
                                });
                            })
                            .show();
                });
            } catch (Exception error) {
                main.post(() -> {
                    if (!isDestroyed() && !isFinishing()) {
                        message("读取服务器歌单失败", readableError(error));
                    }
                });
            }
        });
    }

    private void runLibraryLoad(
            String loadingText,
            LibraryTask task,
            LinearLayout target,
            Runnable backAction
    ) {
        final int requestId = ++browserGeneration;
        removeAlphabetIndexBar();
        target.removeAllViews();
        TextView loading = text(loadingText, 15, MUTED, Typeface.NORMAL);
        target.addView(loading, matchWrap());
        io.execute(() -> {
            try {
                List<LibraryItem> items = task.run();
                main.post(() -> {
                    if (isStaleBrowserRequest(requestId, target)) return;
                    renderLibraryItems(target, items, backAction);
                });
            } catch (Exception error) {
                main.post(() -> {
                    if (isStaleBrowserRequest(requestId, target)) return;
                    showBrowserError(target, "加载失败：" + readableError(error), backAction);
                });
            }
        });
    }

    private void renderLibraryItems(LinearLayout target, List<LibraryItem> items, Runnable backAction) {
        removeAlphabetIndexBar();
        target.removeAllViews();
        if (backAction != null) {
            Button back = smallButton("← 返回列表");
            back.setOnClickListener(v -> backAction.run());
            target.addView(back, size(dp(104), dp(40)));
        }
        if (items.isEmpty()) {
            target.addView(text("这里还没有内容", 16, MUTED, Typeface.NORMAL), matchWrap());
            return;
        }
        for (LibraryItem item : items) {
            LinearLayout row = buildLibraryItemRow(item);
            row.setBackground(MusicTheme.ripple(this, CARD, 18));
            target.addView(row, matchHeight(72));
            addTopMargin(row, 6);
            row.setOnClickListener(view -> openLibraryItem(item, target, () -> renderLibraryItems(target, items, backAction)));
        }
    }

    private LinearLayout buildLibraryItemRow(LibraryItem item) {
        LinearLayout row = row(12);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(12), dp(8), dp(12), dp(8));

        FrameLayout art = artworkFrame(54);
        TextView mark = text(item.type == LibraryItem.Type.ARTIST
                ? "人"
                : (item.type == LibraryItem.Type.FOLDER ? "夹" : "♪"), 21, ACCENT, Typeface.BOLD);
        mark.setGravity(Gravity.CENTER);
        art.addView(mark, match());
        ImageView cover = artworkImage();
        art.addView(cover, match());
        String coverUrl = client.coverUrl(item.coverArt, 300);
        if (!Compat.isBlank(coverUrl)) images.load(coverUrl, cover);
        row.addView(art, size(dp(54), dp(54)));

        LinearLayout meta = column(0);
        TextView title = text(item.title, 16, INK, Typeface.BOLD);
        title.setSingleLine(true);
        TextView subtitle = text(item.subtitle, 13, MUTED, Typeface.NORMAL);
        subtitle.setSingleLine(true);
        meta.addView(title, matchWrap());
        meta.addView(subtitle, matchWrap());
        row.addView(meta, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(text("›", 26, MUTED, Typeface.NORMAL), wrap());
        return row;
    }

    private void openLibraryItem(LibraryItem item, LinearLayout target, Runnable onBack) {
        if (item.type == LibraryItem.Type.ARTIST) {
            runLibraryLoad("正在加载 " + item.title + " 的专辑…",
                    () -> client.artistAlbums(item.id), target, onBack);
            return;
        }
        if (item.type == LibraryItem.Type.PLAYLIST) {
            openServerPlaylist(item, target);
            return;
        }
        if (item.type == LibraryItem.Type.FOLDER) {
            runSongLoadInto("正在加载 " + item.title + " 中的歌曲…",
                    () -> client.musicFolderSongs(item.id), target);
            return;
        }
        final int requestId = ++browserGeneration;
        removeAlphabetIndexBar();
        target.removeAllViews();
        target.addView(text("正在加载专辑「" + item.title + "」…", 15, MUTED, Typeface.NORMAL), matchWrap());
        io.execute(() -> {
            try {
                List<Song> songs = favorites.apply(client.albumSongs(item.id));
                main.post(() -> {
                    if (isStaleBrowserRequest(requestId, target)) return;
                    target.removeAllViews();
                    if (onBack != null) {
                        LinearLayout header = row(10);
                        header.setGravity(Gravity.CENTER_VERTICAL);
                        Button back = smallButton("← 返回专辑");
                        back.setOnClickListener(v -> {
                            browserGeneration++;
                            onBack.run();
                        });
                        header.addView(back, size(dp(96), dp(40)));
                        TextView albumTitle = text(item.title, 15, INK, Typeface.BOLD);
                        albumTitle.setSingleLine(true);
                        header.addView(albumTitle, new LinearLayout.LayoutParams(
                                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                        target.addView(header, matchWrap());
                    }
                    LinearLayout songBox = column(8);
                    target.addView(songBox, matchWrap());
                    addTopMargin(songBox, 8);
                    renderSongs(songBox, songs, false);
                });
            } catch (Exception error) {
                main.post(() -> {
                    if (isStaleBrowserRequest(requestId, target)) return;
                    showBrowserError(target, "加载失败：" + readableError(error), onBack);
                });
            }
        });
    }

    private void runSongLoadInto(String loadingText, SongTask task, LinearLayout target) {
        final boolean isLibraryBrowser = "library_browser".equals(target.getTag());
        final int requestId = isLibraryBrowser ? ++browserGeneration : 0;
        if (isLibraryBrowser) {
            removeAlphabetIndexBar();
        }
        target.removeAllViews();
        target.addView(text(loadingText, 15, MUTED, Typeface.NORMAL), matchWrap());
        io.execute(() -> {
            try {
                List<Song> songs = favorites.apply(task.run());
                main.post(() -> {
                    if (isLibraryBrowser && isStaleBrowserRequest(requestId, target)) return;
                    if (isDestroyed() || isFinishing()) return;
                    renderSongs(target, songs);
                });
            } catch (Exception error) {
                main.post(() -> {
                    if (isLibraryBrowser && isStaleBrowserRequest(requestId, target)) return;
                    if (isDestroyed() || isFinishing()) return;
                    showBrowserError(target, "加载失败：" + readableError(error), null);
                });
            }
        });
    }

    private boolean isStaleBrowserRequest(int requestId, LinearLayout target) {
        return isDestroyed() || isFinishing() || requestId != browserGeneration || target.getWindowToken() == null && !target.isAttachedToWindow() && activeTab != 1;
    }

    private void showBrowserError(LinearLayout target, String text, Runnable retryOrBack) {
        target.removeAllViews();
        TextView err = text(text, 15, ACCENT, Typeface.NORMAL);
        err.setSingleLine(false);
        err.setMaxLines(4);
        target.addView(err, matchWrap());
        if (retryOrBack != null) {
            Button retry = smallButton("重试 / 返回");
            retry.setOnClickListener(v -> retryOrBack.run());
            target.addView(retry, size(dp(112), dp(40)));
            addTopMargin(retry, 10);
        }
    }

    private void showFavorites() {
        ScrollView scroll = new ScrollView(this);
        LinearLayout page = page("我的收藏", "收藏会与服务器同步");
        scroll.addView(page, matchWrap());
        content.addView(scroll, match());

        LinearLayout actions = row(10);
        Button all = secondaryButton("全部收藏");
        Button create = primaryButton("新建收藏夹");
        actions.addView(all, new LinearLayout.LayoutParams(0, dp(54), 1f));
        actions.addView(create, new LinearLayout.LayoutParams(0, dp(54), 1f));
        page.addView(actions, matchHeight(58));
        addTopMargin(actions, 22);

        LinearLayout folders = column(8);
        page.addView(folders, matchWrap());
        addTopMargin(folders, 14);

        LinearLayout songs = column(8);
        page.addView(songs, matchWrap());
        addTopMargin(songs, 14);

        all.setOnClickListener(view -> runSongLoadInto("正在加载收藏…", this::favoriteSongs, songs));
        create.setOnClickListener(view -> promptCreateFavoriteFolder(null, folders, songs));
        renderFavoriteFolders(folders, songs);
        runSongLoadInto("正在加载收藏…", this::favoriteSongs, songs);
    }

    private List<Song> favoriteSongs() throws Exception {
        try {
            return favorites.merge(client.starredSongs());
        } catch (Exception ignored) {
            return favorites.merge(Compat.listOf());
        }
    }

    private void renderFavoriteFolders(LinearLayout target, LinearLayout songTarget) {
        target.removeAllViews();
        TextView title = section("收藏夹");
        target.addView(title, matchWrap());
        List<FavoriteStore.FavoriteFolder> folders = favorites.folders();
        if (folders.isEmpty()) {
            TextView empty = text("还没有收藏夹，点“新建收藏夹”可以按心情、歌手或场景分类。", 14, MUTED, Typeface.NORMAL);
            empty.setPadding(dp(14), dp(12), dp(14), dp(12));
            empty.setBackground(round(CARD, 18));
            target.addView(empty, matchWrap());
            addTopMargin(empty, 10);
            return;
        }
        for (FavoriteStore.FavoriteFolder folder : folders) {
            LinearLayout row = row(12);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(14), dp(10), dp(14), dp(10));
            row.setBackground(round(CARD, 20));
            LinearLayout meta = column(0);
            meta.addView(text(folder.name, 16, INK, Typeface.BOLD), matchWrap());
            meta.addView(text(folder.songs.size() + " 首歌", 13, MUTED, Typeface.NORMAL), matchWrap());
            row.addView(meta, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            Button open = smallButton("打开");
            row.addView(open, size(dp(62), dp(42)));
            View.OnClickListener listener = view ->
                    runSongLoadInto("正在打开 " + folder.name + "…", () -> favorites.folderSongs(folder.id), songTarget);
            row.setOnClickListener(listener);
            open.setOnClickListener(listener);
            row.setOnLongClickListener(view -> {
                confirmDeleteFavoriteFolder(folder, target, songTarget);
                return true;
            });
            target.addView(row, matchHeight(70));
            addTopMargin(row, 8);
        }
    }

    private void promptCreateFavoriteFolder(
            Song songToAdd,
            LinearLayout folderTarget,
            LinearLayout songTarget
    ) {
        EditText input = field("收藏夹名称");
        input.setSingleLine(true);
        new AlertDialog.Builder(this)
                .setTitle("新建收藏夹")
                .setView(input)
                .setNegativeButton("取消", null)
                .setPositiveButton("创建", (dialog, which) -> {
                    FavoriteStore.FavoriteFolder folder = favorites.createFolder(input.getText().toString());
                    if (songToAdd != null) {
                        favorites.addToFolder(folder.id, songToAdd);
                        toast("已加入 " + folder.name);
                    } else {
                        toast("已创建 " + folder.name);
                    }
                    if (folderTarget != null && songTarget != null) {
                        renderFavoriteFolders(folderTarget, songTarget);
                        runSongLoadInto("正在打开 " + folder.name + "…", () -> favorites.folderSongs(folder.id), songTarget);
                    }
                })
                .show();
    }

    private void showFavoriteFolderPicker(Song song) {
        List<FavoriteStore.FavoriteFolder> folders = favorites.folders();
        String[] items = new String[folders.size() + 1];
        items[0] = "新建收藏夹";
        for (int i = 0; i < folders.size(); i++) items[i + 1] = folders.get(i).name;
        new AlertDialog.Builder(this)
                .setTitle("加入收藏夹")
                .setItems(items, (dialog, which) -> {
                    if (which == 0) {
                        promptCreateFavoriteFolder(song, null, null);
                        return;
                    }
                    FavoriteStore.FavoriteFolder folder = folders.get(which - 1);
                    favorites.addToFolder(folder.id, song);
                    toast("已加入 " + folder.name);
                })
                .show();
    }

    private void confirmDeleteFavoriteFolder(
            FavoriteStore.FavoriteFolder folder,
            LinearLayout folderTarget,
            LinearLayout songTarget
    ) {
        new AlertDialog.Builder(this)
                .setTitle("删除收藏夹")
                .setMessage("只删除这个分类，不会删除歌曲文件。")
                .setNegativeButton("取消", null)
                .setPositiveButton("删除", (dialog, which) -> {
                    favorites.deleteFolder(folder.id);
                    renderFavoriteFolders(folderTarget, songTarget);
                    runSongLoadInto("正在加载收藏…", this::favoriteSongs, songTarget);
                    toast("已删除 " + folder.name);
                })
                .show();
    }

    private void showSettings() {
        ScrollView scroll = new ScrollView(this);
        LinearLayout page = page("设置", "Gerbee随身听 " + BuildConfig.VERSION_NAME);
        scroll.addView(page, matchWrap());
        content.addView(scroll, match());

        LinearLayout appearance = settingsCard("外观主题", MusicTheme.preferenceLabel(this) + " · 点击切换");
        appearance.setTag("theme_picker");
        appearance.setContentDescription("外观主题，当前" + MusicTheme.preferenceLabel(this) + "，点击切换");
        appearance.setFocusable(true);
        appearance.setBackground(MusicTheme.ripple(this, CARD, 22));
        appearance.setOnClickListener(view -> showThemePicker());
        page.addView(appearance, matchWrap());
        addTopMargin(appearance, 24);

        addWallpaperSettingsCard(page);

        LinearLayout server = settingsCard("当前服务器", config.baseUrl + "\n" + (config.apiKey ? "API Key 登录" : config.username));
        page.addView(server, matchWrap());
        addTopMargin(server, 14);

        Button test = secondaryButton("测试服务器连接");
        page.addView(test, matchHeight(56));
        addTopMargin(test, 18);
        test.setOnClickListener(view -> {
            test.setEnabled(false);
            io.execute(() -> {
                try {
                    client.ping();
                    main.post(() -> {
                        test.setEnabled(true);
                        toast("服务器连接正常");
                    });
                } catch (Exception error) {
                    main.post(() -> {
                        test.setEnabled(true);
                        message("连接失败", readableError(error));
                    });
                }
            });
        });

        Button supportAuthor = secondaryButton("请作者喝杯咖啡");
        supportAuthor.setTag("support_author");
        page.addView(supportAuthor, matchHeight(56));
        addTopMargin(supportAuthor, 12);
        supportAuthor.setOnClickListener(view -> showSupportAuthorDialog());

        Button checkUpdate = secondaryButton("检查更新");
        checkUpdate.setTag("check_update");
        page.addView(checkUpdate, matchHeight(56));
        addTopMargin(checkUpdate, 12);
        checkUpdate.setOnClickListener(view -> checkForUpdates(checkUpdate));

        Button logout = secondaryButton("更换服务器");
        logout.setTextColor(ACCENT);
        page.addView(logout, matchHeight(56));
        addTopMargin(logout, 12);
        logout.setOnClickListener(view -> new AlertDialog.Builder(this)
                .setTitle("更换服务器？")
                .setMessage("本机保存的登录信息会被清除，收藏仍保留在服务器。")
                .setNegativeButton("取消", null)
                .setPositiveButton("清除并返回", (dialog, which) -> {
                    credentials.clear();
                    config = new ServerConfig("", "", "", false);
                    client = null;
                    if (playback != null) {
                        // Stop audio and drop every reference to the old server before the login
                        // screen: otherwise playback continues with the previous credentials and
                        // stale metadata stays visible.
                        playback.stopAndClear();
                    }
                    showLogin();
                })
                .show());

        TextView about = text(
                "这是独立实现的 Subsonic 客户端。服务器地址、用户名和密码只保存在本机。",
                14,
                MUTED,
                Typeface.NORMAL
        );
        about.setGravity(Gravity.CENTER);
        page.addView(about, matchWrap());
        addTopMargin(about, 24);
    }

    private void showSupportAuthorDialog() {
        if (supportAuthorDialog != null && supportAuthorDialog.isShowing()) {
            supportAuthorDialog.dismiss();
        }
        Dialog dialog = new Dialog(this, MusicTheme.themeResId(this));
        FrameLayout host = new FrameLayout(this);
        MusicTheme.applyRootBackground(host);

        LinearLayout container = column(0);
        host.addView(container, match());

        LinearLayout topBar = row(10);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setPadding(dp(18), dp(14), dp(18), dp(10));
        Button back = smallButton("← 返回");
        back.setTag("support_close");
        back.setOnClickListener(v -> dialog.dismiss());
        topBar.addView(back, size(dp(84), dp(40)));
        TextView heading = text("请作者喝杯咖啡", 20, INK, Typeface.BOLD);
        topBar.addView(heading, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        container.addView(topBar, matchWrap());

        ScrollView scroll = new ScrollView(this);
        scroll.setClipToPadding(false);
        LinearLayout body = column(0);
        body.setPadding(dp(20), dp(8), dp(20), dp(32));
        scroll.addView(body, matchWrap());
        container.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        TextView intro = text(
                "如果 Gerbee随身听 对你有帮助，欢迎请作者喝杯咖啡。支持完全自愿，所有功能永久免费开放。\n"
                        + "本机扫码可点击二维码下方的「保存到相册」，再打开微信或支付宝扫一扫选择相册识别。",
                14, MUTED, Typeface.NORMAL);
        intro.setSingleLine(false);
        intro.setMaxLines(6);
        body.addView(intro, matchWrap());

        LinearLayout wechatCard = buildQrCard(
                "微信支付",
                R.drawable.qr_wechat_pay,
                "qr_wechat",
                "Gerbee-WeChatPay-QR.jpg"
        );
        body.addView(wechatCard, matchWrap());
        addTopMargin(wechatCard, 18);

        LinearLayout alipayCard = buildQrCard(
                "支付宝",
                R.drawable.qr_alipay,
                "qr_alipay",
                "Gerbee-Alipay-QR.jpg"
        );
        body.addView(alipayCard, matchWrap());
        addTopMargin(alipayCard, 18);

        supportAuthorDialog = dialog;
        dialog.setContentView(host);
        Window window = dialog.getWindow();
        if (window != null) {
            MusicTheme.applyWindow(window, host);
        }
        dialog.setOnDismissListener(ignored -> {
            if (supportAuthorDialog == dialog) {
                supportAuthorDialog = null;
            }
        });
        dialog.show();
        if (window != null) {
            window.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT);
        }
    }

    private LinearLayout buildQrCard(String channelName, int drawableRes, String imageTag, String saveFileName) {
        LinearLayout card = column(0);
        card.setPadding(dp(18), dp(18), dp(18), dp(18));
        card.setBackground(round(CARD, 24));

        TextView label = text(channelName, 17, INK, Typeface.BOLD);
        label.setGravity(Gravity.CENTER);
        card.addView(label, matchWrap());

        ImageView qrImage = new ImageView(this);
        qrImage.setTag(imageTag);
        qrImage.setContentDescription(channelName + "收款二维码");
        qrImage.setImageResource(drawableRes);
        qrImage.setAdjustViewBounds(true);
        qrImage.setScaleType(ImageView.ScaleType.FIT_CENTER);
        qrImage.setBackground(round(Color.WHITE, 18));
        qrImage.setClipToOutline(true);
        LinearLayout.LayoutParams qrParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        );
        qrParams.topMargin = dp(14);
        card.addView(qrImage, qrParams);

        Button saveBtn = smallButton("保存" + channelName + "收款码到相册");
        saveBtn.setTextColor(ACCENT);
        saveBtn.setOnClickListener(v -> saveQrToGallery(drawableRes, saveFileName, channelName));
        card.addView(saveBtn, matchHeight(44));
        addTopMargin(saveBtn, 14);
        return card;
    }

    private void saveQrToGallery(int drawableRes, String fileName, String channelName) {
        if (Build.VERSION.SDK_INT < 29) {
            toast("请直接截屏保存，然后在" + channelName + "扫一扫中选择相册识别");
            return;
        }
        Context appContext = getApplicationContext();
        io.execute(() -> {
            Uri inserted = null;
            try {
                ContentValues values = new ContentValues();
                values.put(MediaStore.Images.Media.DISPLAY_NAME, fileName);
                values.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
                values.put(MediaStore.Images.Media.RELATIVE_PATH,
                        Environment.DIRECTORY_PICTURES + "/GerbeeWalkman");
                values.put(MediaStore.Images.Media.IS_PENDING, 1);

                inserted = appContext.getContentResolver()
                        .insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
                if (inserted == null) {
                    throw new IOException("无法写入系统相册");
                }
                try (InputStream in = appContext.getResources().openRawResource(drawableRes);
                     OutputStream out = appContext.getContentResolver().openOutputStream(inserted)) {
                    if (out == null) throw new IOException("无法打开相册输出流");
                    byte[] buffer = new byte[16 * 1024];
                    int read;
                    while ((read = in.read(buffer)) != -1) {
                        out.write(buffer, 0, read);
                    }
                    out.flush();
                }
                ContentValues done = new ContentValues();
                done.put(MediaStore.Images.Media.IS_PENDING, 0);
                appContext.getContentResolver().update(inserted, done, null, null);
                main.post(() -> {
                    if (!isDestroyed() && !isFinishing()) {
                        toast(channelName + "收款码已保存到系统相册");
                    }
                });
            } catch (Exception error) {
                if (inserted != null) {
                    try {
                        appContext.getContentResolver().delete(inserted, null, null);
                    } catch (RuntimeException ignored) {
                    }
                }
                main.post(() -> {
                    if (!isDestroyed() && !isFinishing()) {
                        toast("保存失败，可直接截屏后使用" + channelName + "扫码");
                    }
                });
            }
        });
    }

    private void showThemePicker() {
        MusicTheme.Mode[] modes = MusicTheme.Mode.values();
        String[] labels = {"深色", "浅色", "跟随系统", "自定义图片"};
        new AlertDialog.Builder(this)
                .setTitle("外观主题")
                .setSingleChoiceItems(labels, MusicTheme.preference(this).ordinal(), (dialog, which) -> {
                    dialog.dismiss();
                    MusicTheme.Mode selected = modes[which];
                    if (selected == MusicTheme.Mode.CUSTOM && !MusicTheme.hasCustomWallpaper(this)) {
                        launchWallpaperPicker();
                        return;
                    }
                    if (selected == MusicTheme.preference(this)) return;
                    MusicTheme.setPreference(this, selected);
                    recreate();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void addWallpaperSettingsCard(LinearLayout page) {
        LinearLayout card = column(0);
        card.setPadding(dp(20), dp(18), dp(20), dp(18));
        card.setBackground(round(CARD, 22));
        page.addView(card, matchWrap());
        addTopMargin(card, 14);

        boolean hasImage = MusicTheme.hasCustomWallpaper(this);
        boolean active = MusicTheme.isCustomWallpaperActive(this);

        LinearLayout headerRow = row(14);
        headerRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout titleBox = column(0);
        titleBox.addView(text("自定义背景图片", 16, INK, Typeface.BOLD), matchWrap());
        String summary = active
                ? ("已启用 · " + MusicTheme.customStyleLabel(this) + " · 遮罩 " + MusicTheme.scrimPercent(this) + "%")
                : (hasImage ? "已保存自定义图片 · 点击可启用或更换" : "从相册上传图片作为全局与播放器背景");
        TextView subtitleView = text(summary, 13, MUTED, Typeface.NORMAL);
        subtitleView.setSingleLine(false);
        subtitleView.setMaxLines(2);
        titleBox.addView(subtitleView, matchWrap());
        addTopMargin(subtitleView, 5);
        headerRow.addView(titleBox, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        if (hasImage) {
            Bitmap previewBitmap = MusicTheme.loadWallpaperBitmap(this);
            if (previewBitmap != null) {
                FrameLayout thumbFrame = artworkFrame(56);
                ImageView thumb = artworkImage();
                thumb.setImageBitmap(previewBitmap);
                thumbFrame.addView(thumb, match());
                headerRow.addView(thumbFrame, size(dp(56), dp(56)));
            }
        }
        card.addView(headerRow, matchWrap());

        LinearLayout actionsRow = row(10);
        Button uploadButton = smallButton(hasImage ? "更换图片" : "上传背景图片");
        uploadButton.setTag("upload_wallpaper");
        uploadButton.setTextColor(ACCENT);
        uploadButton.setOnClickListener(v -> launchWallpaperPicker());
        actionsRow.addView(uploadButton, new LinearLayout.LayoutParams(0, dp(42), 1f));

        if (hasImage && !active) {
            Button enableButton = smallButton("启用当前图片");
            enableButton.setOnClickListener(v -> {
                MusicTheme.setPreference(this, MusicTheme.Mode.CUSTOM);
                recreate();
            });
            actionsRow.addView(enableButton, new LinearLayout.LayoutParams(0, dp(42), 1f));
        }

        if (active) {
            Button styleButton = smallButton("色调：" + MusicTheme.customStyleLabel(this));
            styleButton.setTag("custom_style_picker");
            styleButton.setOnClickListener(v -> showCustomStylePicker());
            actionsRow.addView(styleButton, new LinearLayout.LayoutParams(0, dp(42), 1.15f));
        }

        if (hasImage) {
            Button clearButton = smallButton("移除");
            clearButton.setOnClickListener(v -> new AlertDialog.Builder(this)
                    .setTitle("移除自定义背景图片？")
                    .setMessage("移除后将删除本机保存的背景图片，并恢复默认深色主题。")
                    .setNegativeButton("取消", null)
                    .setPositiveButton("移除", (d, w) -> {
                        MusicTheme.clearCustomWallpaper(this);
                        toast("已移除自定义背景图片");
                        recreate();
                    })
                    .show());
            actionsRow.addView(clearButton, size(dp(64), dp(42)));
        }
        card.addView(actionsRow, matchHeight(44));
        addTopMargin(actionsRow, 14);

        if (active) {
            int minScrim = MusicTheme.minScrimPercent();
            int maxScrim = MusicTheme.maxScrimPercent();
            int currentScrim = MusicTheme.scrimPercent(this);
            TextView scrimLabel = text("背景遮罩浓度：" + currentScrim + "%", 13, MUTED, Typeface.NORMAL);
            card.addView(scrimLabel, matchWrap());
            addTopMargin(scrimLabel, 14);

            SeekBar scrimSeek = new SeekBar(this);
            scrimSeek.setContentDescription("背景遮罩浓度");
            scrimSeek.setMax(maxScrim - minScrim);
            scrimSeek.setProgress(currentScrim - minScrim);
            scrimSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override
                public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                    int percent = minScrim + progress;
                    scrimLabel.setText("背景遮罩浓度：" + percent + "%");
                    subtitleView.setText("已启用 · " + MusicTheme.customStyleLabel(MainActivity.this)
                            + " · 遮罩 " + percent + "%");
                    if (fromUser) {
                        MusicTheme.setScrimPercent(MainActivity.this, percent);
                        if (root.getBackground() instanceof MusicTheme.WallpaperDrawable wallpaper) {
                            wallpaper.updateScrim(theme.dark, percent);
                        }
                    }
                }

                @Override
                public void onStartTrackingTouch(SeekBar bar) {
                }

                @Override
                public void onStopTrackingTouch(SeekBar bar) {
                }
            });
            card.addView(scrimSeek, matchHeight(40));
            addTopMargin(scrimSeek, 4);
        }
    }

    private void showCustomStylePicker() {
        MusicTheme.CustomStyle[] styles = MusicTheme.CustomStyle.values();
        String[] labels = {
                "自动适配（根据图片明暗自动选择）",
                "深色玻璃（浅色文字）",
                "浅色玻璃（深色文字）"
        };
        new AlertDialog.Builder(this)
                .setTitle("自定义背景卡片与文字色调")
                .setSingleChoiceItems(labels, MusicTheme.customStyle(this).ordinal(), (dialog, which) -> {
                    dialog.dismiss();
                    MusicTheme.CustomStyle selected = styles[which];
                    if (selected == MusicTheme.customStyle(this)) return;
                    MusicTheme.setCustomStyle(this, selected);
                    recreate();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void launchWallpaperPicker() {
        Intent openDoc = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("image/*");
        try {
            startActivityForResult(openDoc, REQ_PICK_WALLPAPER);
        } catch (RuntimeException primaryError) {
            try {
                Intent getContent = new Intent(Intent.ACTION_GET_CONTENT)
                        .addCategory(Intent.CATEGORY_OPENABLE)
                        .setType("image/*");
                startActivityForResult(Intent.createChooser(getContent, "选择背景图片"), REQ_PICK_WALLPAPER);
            } catch (RuntimeException fallbackError) {
                message("无法打开相册", "未找到系统图片选择器，请检查系统文件管理组件是否可用。");
            }
        }
    }

    private void handlePickedWallpaper(Uri imageUri) {
        if (imageUri == null) return;
        toast("正在处理背景图片…");
        Context appContext = getApplicationContext();
        io.execute(() -> {
            try (InputStream stream = appContext.getContentResolver().openInputStream(imageUri)) {
                MusicTheme.saveCustomWallpaper(appContext, stream);
                main.post(() -> {
                    if (isDestroyed() || isFinishing()) return;
                    toast("已应用自定义背景图片");
                    recreate();
                });
            } catch (Exception error) {
                main.post(() -> {
                    if (isDestroyed() || isFinishing()) return;
                    String detail = error instanceof IOException && Compat.isNotBlank(error.getMessage())
                            ? error.getMessage()
                            : "无法读取所选图片，请选择 JPG、PNG 或 WebP 格式的图片";
                    message("设置背景失败", detail);
                });
            }
        });
    }

    private void checkForUpdates(Button trigger) {
        trigger.setEnabled(false);
        trigger.setText("正在检查更新…");
        io.execute(() -> {
            try {
                AppUpdater.ReleaseInfo release = updater.checkLatest(BuildConfig.VERSION_NAME);
                main.post(() -> {
                    if (isDestroyed() || isFinishing()) return;
                    trigger.setEnabled(true);
                    trigger.setText("检查更新");
                    if (!release.hasUpdate) {
                        toast("当前已是最新版本（v" + BuildConfig.VERSION_NAME + "）");
                    } else {
                        showUpdateAvailableDialog(release);
                    }
                });
            } catch (Exception error) {
                main.post(() -> {
                    if (isDestroyed() || isFinishing()) return;
                    trigger.setEnabled(true);
                    trigger.setText("检查更新");
                    message("检查更新失败", readableUpdateError(error));
                });
            }
        });
    }

    private void showUpdateAvailableDialog(AppUpdater.ReleaseInfo release) {
        ScrollView scroll = new ScrollView(this);
        LinearLayout layout = column(0);
        layout.setPadding(dp(20), dp(12), dp(20), dp(8));
        scroll.addView(layout, matchWrap());

        String meta = "当前版本：v" + BuildConfig.VERSION_NAME
                + "  →  最新版本：" + release.displayVersion
                + (release.apkSize > 0 ? "\n安装包大小：" + AppUpdater.formatSize(release.apkSize) : "");
        TextView metaView = text(meta, 14, ACCENT, Typeface.BOLD);
        metaView.setSingleLine(false);
        metaView.setMaxLines(4);
        layout.addView(metaView, matchWrap());

        String notesBody = Compat.isBlank(release.notes) ? "包含功能优化与问题修复。" : release.notes;
        TextView notesView = text(notesBody, 14, INK, Typeface.NORMAL);
        notesView.setSingleLine(false);
        notesView.setEllipsize(null);
        layout.addView(notesView, matchWrap());
        addTopMargin(notesView, 12);

        new AlertDialog.Builder(this)
                .setTitle("发现新版本 " + release.displayVersion)
                .setView(scroll)
                .setNegativeButton("稍后", null)
                .setPositiveButton("立即更新", (dialog, which) -> startInAppUpdate(release))
                .show();
    }

    private void startInAppUpdate(AppUpdater.ReleaseInfo release) {
        if (activeUpdateCancel != null) {
            activeUpdateCancel.set(true);
        }
        if (updateProgressDialog != null) {
            updateProgressDialog.dismiss();
            updateProgressDialog = null;
        }
        AtomicBoolean cancelled = new AtomicBoolean(false);
        activeUpdateCancel = cancelled;

        LinearLayout box = column(0);
        box.setPadding(dp(22), dp(16), dp(22), dp(12));
        TextView statusText = text("正在连接 GitHub 下载安装包…", 14, INK, Typeface.NORMAL);
        statusText.setSingleLine(false);
        statusText.setMaxLines(3);
        box.addView(statusText, matchWrap());

        ProgressBar bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(1000);
        bar.setIndeterminate(true);
        box.addView(bar, matchWrap());
        addTopMargin(bar, 14);

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("正在更新到 " + release.displayVersion)
                .setView(box)
                .setNegativeButton("取消", (d, which) -> cancelled.set(true))
                .create();
        dialog.setCancelable(false);
        dialog.setCanceledOnTouchOutside(false);
        updateProgressDialog = dialog;
        dialog.show();

        Context appContext = getApplicationContext();
        io.execute(() -> {
            try {
                File verifiedApk = updater.downloadAndVerify(appContext, release, (downloaded, total) ->
                        main.post(() -> {
                            if (cancelled.get() || isDestroyed() || isFinishing() || !dialog.isShowing()) {
                                return;
                            }
                            if (total > 0L) {
                                int permille = (int) Math.min(1000L, (downloaded * 1000L) / total);
                                int percent = permille / 10;
                                bar.setIndeterminate(false);
                                bar.setProgress(permille);
                                statusText.setText("正在下载安装包… " + percent + "%（"
                                        + AppUpdater.formatSize(downloaded) + " / "
                                        + AppUpdater.formatSize(total) + "）");
                            } else {
                                bar.setIndeterminate(true);
                                statusText.setText("正在下载安装包… 已下载 "
                                        + AppUpdater.formatSize(downloaded));
                            }
                        }), cancelled);
                main.post(() -> {
                    dismissUpdateDialog(dialog);
                    if (cancelled.get() || isDestroyed() || isFinishing()) return;
                    promptOrInstallApk(verifiedApk);
                });
            } catch (AppUpdater.CancelledException ignored) {
                main.post(() -> {
                    dismissUpdateDialog(dialog);
                    if (!isDestroyed() && !isFinishing()) {
                        toast("已取消更新");
                    }
                });
            } catch (Exception error) {
                main.post(() -> {
                    dismissUpdateDialog(dialog);
                    if (!cancelled.get() && !isDestroyed() && !isFinishing()) {
                        message("更新失败", readableUpdateError(error));
                    }
                });
            }
        });
    }

    private void dismissUpdateDialog(Dialog dialog) {
        if (dialog != null && dialog.isShowing()) {
            try {
                dialog.dismiss();
            } catch (RuntimeException ignored) {
            }
        }
        if (updateProgressDialog == dialog) {
            updateProgressDialog = null;
        }
    }

    private void promptOrInstallApk(File apkFile) {
        if (apkFile == null || !apkFile.isFile()) {
            message("安装失败", "安装包文件不存在，请重新检查更新");
            return;
        }
        if (!AppUpdater.canInstallPackages(this)) {
            pendingInstallApk = apkFile;
            new AlertDialog.Builder(this)
                    .setTitle("需要开启安装权限")
                    .setMessage("新版本安装包已下载并通过 SHA-256 校验。\n\n"
                            + "首次应用内直接更新需要开启「允许安装未知应用」权限，开启后返回即可自动开始安装。")
                    .setNegativeButton("取消", (d, w) -> pendingInstallApk = null)
                    .setPositiveButton("去开启", (d, w) -> {
                        try {
                            startActivityForResult(
                                    AppUpdater.unknownSourcesSettingsIntent(this),
                                    REQ_INSTALL_PERMISSION
                            );
                        } catch (RuntimeException error) {
                            pendingInstallApk = null;
                            message("无法打开权限设置", "请在系统设置中允许 Gerbee随身听 安装未知应用后重试。");
                        }
                    })
                    .show();
            return;
        }
        pendingInstallApk = null;
        try {
            AppUpdater.installApk(this, apkFile);
            toast("正在启动覆盖更新…");
        } catch (Exception error) {
            message("安装失败", readableUpdateError(error));
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PICK_WALLPAPER) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                handlePickedWallpaper(data.getData());
            }
            return;
        }
        if (requestCode == REQ_INSTALL_PERMISSION && pendingInstallApk != null) {
            File apk = pendingInstallApk;
            if (AppUpdater.canInstallPackages(this)) {
                pendingInstallApk = null;
                promptOrInstallApk(apk);
            } else {
                toast("尚未开启安装权限，未执行更新");
            }
        }
    }

    private String readableUpdateError(Exception error) {
        if (error instanceof AppUpdater.UpdateException && Compat.isNotBlank(error.getMessage())) {
            return error.getMessage();
        }
        String msg = error == null ? null : error.getMessage();
        if (msg != null) {
            if (msg.contains("Unable to resolve host")) return "无法连接 GitHub，请检查网络";
            if (msg.contains("timeout") || msg.contains("timed out")) return "连接 GitHub 超时，请稍后重试";
            if (msg.contains("Connection refused") || msg.contains("Connection reset")) {
                return "GitHub 连接中断，请稍后重试";
            }
        }
        return "无法从 GitHub 获取更新，请检查网络后重试";
    }

    private LinearLayout page(String title, String subtitle) {
        LinearLayout page = column(0);
        page.setPadding(dp(22), dp(24), dp(22), dp(28));
        TextView titleView = text(title, 30, INK, Typeface.BOLD);
        page.addView(titleView, wrap());
        TextView subtitleView = text(subtitle, 15, MUTED, Typeface.NORMAL);
        page.addView(subtitleView, wrap());
        addTopMargin(subtitleView, 4);
        return page;
    }

    private interface SongTask {
        List<Song> run() throws Exception;
    }

    private interface SearchAction {
        void run(String query);
    }

    private void addSearchBar(LinearLayout page, String hint, SearchAction action) {
        LinearLayout searchRow = row(10);
        EditText search = field(hint);
        search.setSingleLine(true);
        search.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        Button button = primaryButton("搜索");
        searchRow.addView(search, new LinearLayout.LayoutParams(0, dp(54), 1f));
        searchRow.addView(button, size(dp(76), dp(54)));
        page.addView(searchRow, matchHeight(58));
        addTopMargin(searchRow, 20);

        View.OnClickListener submit = view -> performSearch(search, action);
        button.setOnClickListener(submit);
        search.setOnEditorActionListener((view, actionId, event) -> {
            boolean keyboardSearch = actionId == EditorInfo.IME_ACTION_SEARCH;
            boolean enter = event != null
                    && event.getKeyCode() == KeyEvent.KEYCODE_ENTER
                    && event.getAction() == KeyEvent.ACTION_UP;
            if (keyboardSearch || enter) {
                performSearch(search, action);
                return true;
            }
            return false;
        });
    }

    private void performSearch(EditText search, SearchAction action) {
        String query = search.getText().toString().trim();
        if (Compat.isBlank(query)) {
            toast("请输入要搜索的内容");
            return;
        }
        action.run(query);
    }

    private void runSongLoad(String loadingText, SongTask task, LinearLayout page, boolean replaceExisting) {
        LinearLayout target;
        if (replaceExisting) {
            View old = page.findViewWithTag("song_results");
            if (old != null) page.removeView(old);
        }
        target = column(8);
        target.setTag("song_results");
        page.addView(target, matchWrap());
        addTopMargin(target, 14);
        TextView loading = text(loadingText, 15, MUTED, Typeface.NORMAL);
        target.addView(loading, matchWrap());
        io.execute(() -> {
            try {
                List<Song> songs = favorites.apply(task.run());
                main.post(() -> renderSongs(target, songs, false));
            } catch (Exception error) {
                main.post(() -> {
                    target.removeAllViews();
                    TextView problem = text("加载失败：" + readableError(error), 15, ACCENT, Typeface.NORMAL);
                    problem.setPadding(dp(14), dp(18), dp(14), dp(18));
                    problem.setBackground(round(CARD, 18));
                    target.addView(problem, matchWrap());
                });
            }
        });
    }

    private void renderSongs(LinearLayout target, List<Song> songs) {
        renderSongs(target, songs, true);
    }

    private void renderSongs(LinearLayout target, List<Song> songs, boolean sortable) {
        target.removeAllViews();
        removeAlphabetIndexBar();
        List<Song> sorted = sortable ? sortedSongs(songs) : new ArrayList<>(songs == null ? Compat.listOf() : songs);
        visibleSongs = new ArrayList<>(sorted);
        if (sorted.isEmpty()) {
            TextView empty = text("这里还没有歌曲", 16, MUTED, Typeface.NORMAL);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(0, dp(40), 0, dp(40));
            target.addView(empty, matchWrap());
            return;
        }
        LinearLayout listActions = row(10);
        Button playAll = smallButton("播放全部");
        Button locate = smallButton("正在播放");
        listActions.addView(playAll, new LinearLayout.LayoutParams(0, dp(46), 1f));
        Button sort = null;
        if (sortable) {
            sort = smallButton("排序");
            listActions.addView(sort, new LinearLayout.LayoutParams(0, dp(46), 1f));
        }
        listActions.addView(locate, new LinearLayout.LayoutParams(0, dp(46), 1f));
        target.addView(listActions, matchHeight(50));
        playAll.setOnClickListener(view -> play(sorted, 0));
        if (sort != null) sort.setOnClickListener(view -> showSongSortPicker(target, sorted));
        locate.setOnClickListener(view -> locateCurrentSong(target));
        if (sortable) {
            TextView sortLabel = text("当前排序：" + songSortLabel(songSortMode), 13, MUTED, Typeface.NORMAL);
            target.addView(sortLabel, matchWrap());
        }
        for (int i = 0; i < sorted.size(); i++) {
            Song song = sorted.get(i);
            View row = songRow(song, i, sorted);
            row.setTag("song:" + song.id);
            target.addView(row, matchHeight(76));
        }
        if (sortable) renderAlphabetIndexBar(target, sorted);
    }

    private void showSongSortPicker(LinearLayout target, List<Song> songs) {
        SongSortMode[] modes = SongSortMode.values();
        String[] labels = new String[modes.length];
        int checked = 0;
        for (int i = 0; i < modes.length; i++) {
            labels[i] = songSortLabel(modes[i]);
            if (modes[i] == songSortMode) checked = i;
        }
        new AlertDialog.Builder(this)
                .setTitle("曲库排序")
                .setSingleChoiceItems(labels, checked, (dialog, which) -> {
                    songSortMode = modes[which];
                    dialog.dismiss();
                    renderSongs(target, songs);
                })
                .show();
    }

    private List<Song> sortedSongs(List<Song> songs) {
        List<Song> sorted = new ArrayList<>(songs == null ? Compat.listOf() : songs);
        Comparator<Song> comparator = switch (songSortMode) {
            case ADDED_ASC -> Comparator
                    .comparingLong(this::addedAtMillis)
                    .thenComparing(this::songTitleCompareKey, chineseCollator);
            case ARTIST_ASC -> (left, right) -> compareSongText(
                    left.artist,
                    right.artist,
                    left.title,
                    right.title
            );
            case TITLE_ASC -> (left, right) -> compareSongText(
                    left.title,
                    right.title,
                    left.artist,
                    right.artist
            );
            case ALBUM_ASC -> (left, right) -> compareSongText(
                    left.album,
                    right.album,
                    left.title,
                    right.title
            );
            case YEAR_DESC -> Comparator
                    .comparingInt((Song song) -> song.year)
                    .reversed()
                    .thenComparing(this::songTitleCompareKey, chineseCollator);
            case YEAR_ASC -> Comparator
                    .comparingInt((Song song) -> song.year <= 0 ? Integer.MAX_VALUE : song.year)
                    .thenComparing(this::songTitleCompareKey, chineseCollator);
            case ADDED_DESC -> Comparator
                    .comparingLong(this::addedAtMillis)
                    .reversed()
                    .thenComparing(this::songTitleCompareKey, chineseCollator);
        };
        sorted.sort(comparator);
        return sorted;
    }

    private String songSortLabel(SongSortMode mode) {
        return switch (mode) {
            case ADDED_DESC -> "添加时间：新到旧";
            case ADDED_ASC -> "添加时间：旧到新";
            case ARTIST_ASC -> "歌手拼音：A-Z";
            case TITLE_ASC -> "歌名：A-Z";
            case ALBUM_ASC -> "专辑：A-Z";
            case YEAR_DESC -> "年份：新到旧";
            case YEAR_ASC -> "年份：旧到新";
        };
    }

    private long addedAtMillis(Song song) {
        if (song == null || song.created == null || Compat.isBlank(song.created)) return 0L;
        try {
            return Instant.parse(song.created).toEpochMilli();
        } catch (Exception ignored) {
        }
        try {
            return OffsetDateTime.parse(song.created).toInstant().toEpochMilli();
        } catch (Exception ignored) {
        }
        return 0L;
    }

    private int compareSongText(String left, String right, String leftFallback, String rightFallback) {
        int primary = chineseCollator.compare(songSortText(left), songSortText(right));
        if (primary != 0) return primary;
        return chineseCollator.compare(songSortText(leftFallback), songSortText(rightFallback));
    }

    private String songTitleCompareKey(Song song) {
        return songSortText(song == null ? "" : song.title);
    }

    private String songSortText(String value) {
        return value == null ? "" : value.trim().toLowerCase(Locale.CHINA);
    }

    private void renderAlphabetIndexBar(LinearLayout target, List<Song> sorted) {
        removeAlphabetIndexBar();
        if (content == null || !alphabetIndexEnabled() || sorted == null || sorted.isEmpty()) return;
        boolean[] present = new boolean[ALPHABET_INDEX.length];
        for (Song song : sorted) {
            int index = alphabetIndexPosition(indexLetterForSong(song));
            if (index >= 0) present[index] = true;
        }
        LinearLayout bar = column(0);
        bar.setTag(ALPHABET_INDEX_TAG);
        bar.setGravity(Gravity.CENTER);
        bar.setPadding(0, dp(5), 0, dp(5));
        bar.setBackground(round(CARD, 16));
        for (int i = 0; i < ALPHABET_INDEX.length; i++) {
            char letter = ALPHABET_INDEX[i];
            boolean enabled = present[i];
            TextView item = text(String.valueOf(letter), 10, enabled ? ACCENT : MUTED, Typeface.BOLD);
            item.setGravity(Gravity.CENTER);
            item.setAlpha(enabled ? 1f : 0.38f);
            item.setEnabled(enabled);
            item.setOnClickListener(view -> jumpToAlphabet(target, sorted, letter));
            bar.addView(item, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        }
        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(dp(24), ViewGroup.LayoutParams.MATCH_PARENT);
        params.gravity = Gravity.END | Gravity.CENTER_VERTICAL;
        params.setMargins(0, dp(28), dp(3), dp(28));
        content.addView(bar, params);
    }

    private void removeAlphabetIndexBar() {
        if (content == null) return;
        View old = content.findViewWithTag(ALPHABET_INDEX_TAG);
        if (old != null) content.removeView(old);
    }

    private boolean alphabetIndexEnabled() {
        return songSortMode == SongSortMode.ARTIST_ASC
                || songSortMode == SongSortMode.TITLE_ASC
                || songSortMode == SongSortMode.ALBUM_ASC;
    }

    private void jumpToAlphabet(LinearLayout target, List<Song> sorted, char letter) {
        for (Song song : sorted) {
            if (indexLetterForSong(song) == letter) {
                scrollToSong(target, song.id, false);
                toast(String.valueOf(letter));
                return;
            }
        }
    }

    private char indexLetterForSong(Song song) {
        if (song == null) return '#';
        return firstIndexLetter(switch (songSortMode) {
            case ARTIST_ASC -> Compat.isBlank(song.artist) ? song.title : song.artist;
            case TITLE_ASC -> song.title;
            case ALBUM_ASC -> Compat.isBlank(song.album) ? song.title : song.album;
            default -> song.title;
        });
    }

    private char firstIndexLetter(String value) {
        if (value == null) return '#';
        String clean = value.trim();
        if (clean.isEmpty()) return '#';
        for (int i = 0; i < clean.length(); i++) {
            char ch = clean.charAt(i);
            if (Character.isLetterOrDigit(ch)) {
                if (ch >= 'a' && ch <= 'z') return Character.toUpperCase(ch);
                if (ch >= 'A' && ch <= 'Z') return ch;
                char pinyin = pinyinInitial(ch);
                return pinyin == 0 ? '#' : pinyin;
            }
        }
        return '#';
    }

    private char pinyinInitial(char ch) {
        try {
            byte[] bytes = String.valueOf(ch).getBytes(Charset.forName("GB2312"));
            if (bytes.length < 2) return 0;
            int code = ((bytes[0] & 0xff) - 160) * 100 + ((bytes[1] & 0xff) - 160);
            for (int i = PINYIN_AREA_CODES.length - 1; i >= 0; i--) {
                if (code >= PINYIN_AREA_CODES[i]) return PINYIN_LETTERS[Math.min(i, PINYIN_LETTERS.length - 1)];
            }
        } catch (Exception ignored) {
        }
        return 0;
    }

    private int alphabetIndexPosition(char letter) {
        for (int i = 0; i < ALPHABET_INDEX.length; i++) {
            if (ALPHABET_INDEX[i] == letter) return i;
        }
        return ALPHABET_INDEX.length - 1;
    }

    private void locateCurrentSong(LinearLayout target) {
        Song current = playback == null ? null : playback.current();
        if (current == null) {
            toast("当前没有正在播放的歌曲");
            return;
        }
        if (!scrollToSong(target, current.id, true)) {
            toast("当前歌曲不在这个列表中");
        }
    }

    private boolean scrollToSong(LinearLayout target, String songId, boolean flash) {
        View row = target.findViewWithTag("song:" + songId);
        if (row == null) {
            return false;
        }
        ScrollView scroll = findScrollView(target);
        if (scroll != null) {
            int y = 0;
            View child = row;
            while (child != null && child != scroll) {
                y += child.getTop();
                if (!(child.getParent() instanceof View parent)) break;
                child = parent;
            }
            scroll.smoothScrollTo(0, Math.max(0, y - dp(90)));
        }
        if (flash) {
            row.setBackground(round(theme.dark ? 0xFF294039 : 0xFFD7EADB, 16));
            main.postDelayed(() -> row.setBackground(round(Color.TRANSPARENT, 16)), 1600);
        }
        return true;
    }

    private ScrollView findScrollView(View view) {
        View current = view;
        while (current != null) {
            if (current instanceof ScrollView scrollView) return scrollView;
            if (!(current.getParent() instanceof View parent)) return null;
            current = parent;
        }
        return null;
    }

    private View songRow(Song song, int index, List<Song> queue) {
        LinearLayout row = row(10);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(8), dp(7), dp(8), dp(7));
        row.setBackground(round(Color.TRANSPARENT, 16));

        FrameLayout frame = artworkFrame(58);
        TextView note = text("♪", 24, ACCENT, Typeface.BOLD);
        note.setGravity(Gravity.CENTER);
        frame.addView(note, match());
        ImageView cover = artworkImage();
        frame.addView(cover, match());
        loadArtwork(cover, song);
        row.addView(frame, size(dp(58), dp(58)));

        LinearLayout meta = column(0);
        TextView title = text(song.title, 16, INK, Typeface.BOLD);
        title.setSingleLine(true);
        TextView subtitle = text(song.subtitle(), 13, MUTED, Typeface.NORMAL);
        subtitle.setSingleLine(true);
        meta.addView(title, matchWrap());
        meta.addView(subtitle, matchWrap());
        row.addView(meta, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        boolean favorite = favorites.isFavorite(song);
        Button star = smallButton(favorite ? "♥" : "♡");
        star.setContentDescription(favorite ? "取消收藏" : "收藏歌曲");
        star.setTextColor(favorite ? ACCENT : MUTED);
        star.setTextSize(23);
        star.setBackground(MusicTheme.ripple(this, Color.TRANSPARENT, 24));
        row.addView(star, size(dp(48), dp(48)));
        star.setOnClickListener(view -> toggleFavorite(song, !favorites.isFavorite(song), star));
        row.setOnClickListener(view -> play(queue, index));
        row.setOnLongClickListener(view -> {
            showSongMenu(song, queue, index);
            return true;
        });
        return row;
    }

    private void toggleFavorite(Song song, boolean starred, Button button) {
        button.setEnabled(false);
        if (starred) favorites.put(song);
        else favorites.remove(song);
        button.setText(starred ? "♥" : "♡");
        button.setContentDescription(starred ? "取消收藏" : "收藏歌曲");
        button.setTextColor(starred ? ACCENT : MUTED);
        io.execute(() -> {
            try {
                client.setStarred(song.id, starred);
                main.post(() -> {
                    button.setEnabled(true);
                    toast(starred ? "已加入收藏" : "已取消收藏");
                });
            } catch (Exception error) {
                main.post(() -> {
                    button.setEnabled(true);
                    toast((starred ? "已本机收藏，" : "已从本机收藏移除，") + "服务器同步失败：" + readableError(error));
                });
            }
        });
    }

    private void showSongMenu(Song song, List<Song> queue, int index) {
        String[] actions = {
                "播放",
                "单曲循环播放",
                favorites.isFavorite(song) ? "取消收藏" : "加入收藏",
                "加入本机收藏夹",
                "加入服务器歌单"
        };
        new AlertDialog.Builder(this)
                .setTitle(song.title)
                .setItems(actions, (dialog, which) -> {
                    switch (which) {
                        case 0 -> play(queue, index);
                        case 1 -> playRepeatOne(queue, index);
                        case 2 -> {
                            Button hidden = smallButton("");
                            toggleFavorite(song, !favorites.isFavorite(song), hidden);
                        }
                        case 3 -> showFavoriteFolderPicker(song);
                        case 4 -> showServerPlaylistPicker(song);
                        default -> {
                        }
                    }
                })
                .show();
    }

    private void showModePicker() {
        if (playback == null || playback.current() == null) return;
        String[] modes = {"顺序播放", "完全随机", "单曲循环"};
        new AlertDialog.Builder(this)
                .setTitle("播放模式 · " + playback.modeDescription())
                .setSingleChoiceItems(modes, modeIndex(playback.modeLabel()), (dialog, which) -> {
                    dialog.dismiss();
                    switch (which) {
                        case 0 -> {
                            playback.switchToSequential();
                            toast("已切换顺序播放，从当前歌曲继续");
                        }
                        case 1 -> {
                            playback.switchToPureRandom();
                            toast("已切换完全随机");
                        }
                        case 2 -> {
                            playback.switchToRepeatOne();
                            toast("已切换单曲循环");
                        }
                        default -> {
                        }
                    }
                })
                .show();
    }

    private void showEqualizerPicker() {
        if (playback == null) return;
        String[] presets = playback.equalizerPresetLabels();
        new AlertDialog.Builder(this)
                .setTitle("均衡器")
                .setSingleChoiceItems(presets, playback.equalizerPresetIndex(), (dialog, which) -> {
                    if (playback.isCustomEqualizerPreset(which)) {
                        dialog.dismiss();
                        showManualEqualizerDialog();
                        return;
                    }
                    playback.setEqualizerPreset(which);
                    toast("均衡器：" + playback.equalizerPresetLabel());
                    dialog.dismiss();
                })
                .setNeutralButton("手动设置", (dialog, which) -> showManualEqualizerDialog())
                .show();
    }

    private void showManualEqualizerDialog() {
        if (playback == null) return;
        playback.useCustomEqualizer();
        LinearLayout panel = column(12);
        panel.setPadding(dp(18), dp(10), dp(18), dp(4));
        String[] labels = playback.customEqualizerBandLabels();
        int[] levels = playback.customEqualizerLevels();
        for (int i = 0; i < labels.length; i++) {
            int band = i;
            LinearLayout row = column(4);
            TextView label = text(equalizerBandText(labels[band], levels[band]), 15, INK, Typeface.BOLD);
            SeekBar seek = new SeekBar(this);
            seek.setMax(20);
            seek.setProgress(levels[band] + 10);
            seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override
                public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                    int level = progress - 10;
                    label.setText(equalizerBandText(labels[band], level));
                    if (fromUser && playback != null) playback.setCustomEqualizerBand(band, level);
                }

                @Override
                public void onStartTrackingTouch(SeekBar seekBar) {
                }

                @Override
                public void onStopTrackingTouch(SeekBar seekBar) {
                }
            });
            row.addView(label, matchWrap());
            row.addView(seek, matchHeight(44));
            panel.addView(row, matchWrap());
        }
        new AlertDialog.Builder(this)
                .setTitle("手动均衡器")
                .setView(panel)
                .setNegativeButton("重置", (dialog, which) -> {
                    playback.setCustomEqualizerLevels(new int[]{0, 0, 0, 0, 0});
                    toast("手动均衡器已重置");
                })
                .setPositiveButton("完成", (dialog, which) ->
                        toast("均衡器：" + playback.equalizerPresetLabel()))
                .show();
    }

    private String equalizerBandText(String label, int level) {
        String sign = level > 0 ? "+" : "";
        return label + "  " + sign + level + " dB";
    }

    private void showSpeedPicker() {
        if (playback == null) return;
        float[] speeds = playback.playbackSpeedPresets();
        String[] labels = new String[speeds.length];
        int checked = 0;
        for (int i = 0; i < speeds.length; i++) {
            labels[i] = String.format(Locale.US, "%.2fx", speeds[i]).replace(".00", ".0");
            if (Math.abs(speeds[i] - playback.playbackSpeed()) < 0.01f) checked = i;
        }
        new AlertDialog.Builder(this)
                .setTitle("倍速播放")
                .setSingleChoiceItems(labels, checked, (dialog, which) -> {
                    playback.setPlaybackSpeed(speeds[which]);
                    toast("倍速：" + playback.playbackSpeedLabel());
                    dialog.dismiss();
                })
                .show();
    }

    private int modeIndex(String label) {
        return switch (label) {
            case "完全随机" -> 1;
            case "单曲循环" -> 2;
            default -> 0;
        };
    }

    private void play(List<Song> queue, int index) {
        if (playback == null) {
            toast("播放服务正在启动，请稍后再试");
            return;
        }
        startService(new Intent(this, PlaybackService.class));
        playback.setClient(client);
        playback.playQueue(queue, index);
    }

    private void playRepeatOne(List<Song> queue, int index) {
        if (playback == null) {
            toast("播放服务正在启动，请稍后再试");
            return;
        }
        startService(new Intent(this, PlaybackService.class));
        playback.setClient(client);
        playback.playRepeatOne(queue, index);
        toast("单曲循环播放");
    }

    private void openPlayer() {
        if (playback == null || playback.current() == null) return;
        if (playerDialog != null) playerDialog.dismiss();
        Song song = playback.current();
        Dialog dialog = new Dialog(this, MusicTheme.themeResId(this));
        FrameLayout host = new FrameLayout(this);
        MusicTheme.applyRootBackground(host);
        NowPlayingView player = new NowPlayingView(this, new NowPlayingView.Actions() {
            @Override public void close() { dialog.dismiss(); }
            @Override public void more() {
                if (playback != null && playback.current() != null)
                    showSongMenu(playback.current(), Compat.listOf(playback.current()), 0);
            }
            @Override public void previous() { if (playback != null) playback.previous(); }
            @Override public void toggle() { if (playback != null) playback.toggle(); }
            @Override public void next() { if (playback != null) playback.next(); }
            @Override public void seekTo(int positionMs) {
                if (playback != null) playback.seekTo(positionMs);
            }
            @Override public void chooseMode() { showModePicker(); }
            @Override public void chooseEqualizer() { showEqualizerPicker(); }
            @Override public void chooseSpeed() { showSpeedPicker(); }
        });
        nowPlayingView = player;
        playerDialog = dialog;
        player.setSong(song);
        player.setMode(playback.modeDescription());
        player.setPlayback(playback.isPlaying(), lastLoading);
        player.setProgress(lastPosition, lastDuration);
        player.setLyrics(currentLyrics);
        player.setActiveLyricLine(currentLyricLineIndex);
        host.addView(player, match());
        dialog.setContentView(host);
        Window window = dialog.getWindow();
        if (window != null) MusicTheme.applyWindow(window, host);
        dialog.setOnDismissListener(ignored -> {
            player.release();
            if (nowPlayingView == player) nowPlayingView = null;
            if (playerDialog == dialog) playerDialog = null;
        });
        dialog.show();
        if (window != null) window.setLayout(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT);
        loadArtwork(player.artworkView(), song);
    }

    private void loadArtwork(ImageView target, Song song) {
        target.setTag(null);
        if (song == null) return;
        // Never fetch song.coverArt directly: it comes from the server and may be any URL, which
        // would make the phone issue requests to arbitrary hosts. Always go through the configured
        // server (ImageLoader additionally pins the host and caps the payload).
        if (client == null) return;
        String server = client.coverUrl(song, 600);
        if (!Compat.isBlank(server)) images.load(server, target);
    }

    @Override
    public void onTrackChanged(Song song) {
        main.post(() -> {
            if (isDestroyed()) return;
            if (!displayedSongId.equals(song.id)) {
                displayedSongId = song.id;
                lastPosition = 0;
                lastDuration = (int) Math.min(Integer.MAX_VALUE, Math.max(0L, (long) song.duration * 1000));
            }
            if (miniPlayer != null) {
                miniPlayer.setVisibility(View.VISIBLE);
                miniTitle.setText(song.title);
                miniSubtitle.setText(song.artist);
                miniCover.setImageDrawable(null);
                loadArtwork(miniCover, song);
            }
            if (nowPlayingView != null) {
                nowPlayingView.setSong(song);
                nowPlayingView.setMode(playback == null ? "顺序播放" : playback.modeDescription());
                loadArtwork(nowPlayingView.artworkView(), song);
            }
        });
    }

    @Override
    public void onPlaybackChanged(boolean playing, boolean loading) {
        main.post(() -> {
            lastLoading = loading;
            if (miniToggle != null) {
                miniToggle.setImageDrawable(new MusicIcon(
                        playing ? MusicIcon.Kind.PAUSE : MusicIcon.Kind.PLAY, INK, dp(24)));
                miniToggle.setContentDescription(loading ? "加载中，点击暂停或继续" : playing ? "暂停" : "播放");
                miniToggle.setAlpha(loading ? 0.5f : 1f);
            }
            if (nowPlayingView != null) nowPlayingView.setPlayback(playing, loading);
        });
    }

    @Override
    public void onProgress(int position, int duration) {
        main.post(() -> {
            lastPosition = position;
            lastDuration = duration;
            if (nowPlayingView != null) nowPlayingView.setProgress(position, duration);
        });
    }

    @Override
    public void onModeChanged(String mode) {
        main.post(() -> { if (nowPlayingView != null) nowPlayingView.setMode(playback == null ? mode : playback.modeDescription()); });
    }

    @Override
    public void onLyricsLoaded(LyricsDocument lyrics) {
        main.post(() -> {
            currentLyrics = lyrics == null ? LyricsDocument.empty() : lyrics;
            currentLyricLineIndex = -1;
            if (nowPlayingView != null) nowPlayingView.setLyrics(currentLyrics);
        });
    }

    @Override
    public void onLyricLineChanged(int index, String text) {
        main.post(() -> {
            currentLyricLineIndex = index;
            if (nowPlayingView != null) nowPlayingView.setActiveLyricLine(index);
        });
    }

    @Override
    public void onPlaybackError(String message) {
        main.post(() -> { if (!isDestroyed()) message("播放失败", message); });
    }


    private LinearLayout settingsCard(String title, String value) {
        LinearLayout card = column(0);
        card.setPadding(dp(20), dp(18), dp(20), dp(18));
        card.setBackground(round(CARD, 22));
        card.addView(text(title, 16, INK, Typeface.BOLD), matchWrap());
        TextView detail = text(value, 14, MUTED, Typeface.NORMAL);
        card.addView(detail, matchWrap());
        addTopMargin(detail, 7);
        return card;
    }

    private FrameLayout artworkFrame(int size) {
        FrameLayout frame = new FrameLayout(this);
        frame.setClipToOutline(true);
        frame.setBackground(round(DEEP, Math.max(12, size / 8)));
        return frame;
    }

    private ImageView artworkImage() {
        ImageView image = new ImageView(this);
        image.setScaleType(ImageView.ScaleType.CENTER_CROP);
        image.setClipToOutline(true);
        return image;
    }

    private EditText field(String hint) {
        EditText field = new EditText(this);
        field.setHint(hint);
        field.setTextSize(16);
        field.setTextColor(INK);
        field.setHintTextColor(MUTED);
        field.setSingleLine(true);
        field.setPadding(dp(16), 0, dp(16), 0);
        field.setBackground(round(DEEP, 16));
        return field;
    }

    private Button primaryButton(String label) {
        Button button = new Button(this);
        button.setText(label);
        button.setTextSize(16);
        button.setTextColor(theme.ON_ACCENT);
        button.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        button.setAllCaps(false);
        button.setPadding(dp(12), 0, dp(12), 0);
        button.setBackground(MusicTheme.ripple(this, ACCENT, 16));
        return button;
    }

    private Button secondaryButton(String label) {
        Button button = primaryButton(label);
        button.setTextColor(INK);
        button.setBackground(MusicTheme.ripple(this, CARD, 16));
        return button;
    }

    private Button smallButton(String label) {
        Button button = secondaryButton(label);
        button.setTextSize(13);
        button.setPadding(dp(6), 0, dp(6), 0);
        button.setBackground(MusicTheme.ripple(this, DEEP, 14));
        return button;
    }

    private TextView section(String value) {
        return text(value, 21, INK, Typeface.BOLD);
    }

    private TextView text(String value, int sp, int color, int style) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(sp);
        view.setTextColor(color);
        view.setTypeface(Typeface.DEFAULT, style);
        view.setLineSpacing(0, 1.18f);
        view.setEllipsize(TextUtils.TruncateAt.END);
        return view;
    }

    private LinearLayout column(int gap) {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        if (Build.VERSION.SDK_INT >= 29) layout.setDividerPadding(gap);
        return layout;
    }

    private LinearLayout row(int gap) {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.HORIZONTAL);
        if (gap > 0) {
            layout.setShowDividers(LinearLayout.SHOW_DIVIDER_MIDDLE);
            GradientDrawable divider = new GradientDrawable();
            divider.setColor(Color.TRANSPARENT);
            divider.setSize(dp(gap), 1);
            layout.setDividerDrawable(divider);
        }
        return layout;
    }

    private GradientDrawable round(int color, int radiusDp) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(dp(radiusDp));
        return drawable;
    }

    private void addTopMargin(View view, int value) {
        ViewGroup.LayoutParams params = view.getLayoutParams();
        if (params instanceof ViewGroup.MarginLayoutParams margins) {
            margins.topMargin = dp(value);
            view.setLayoutParams(margins);
        }
    }

    private void addLeftMargin(View view, int value) {
        ViewGroup.LayoutParams params = view.getLayoutParams();
        if (params instanceof ViewGroup.MarginLayoutParams margins) {
            margins.leftMargin = dp(value);
            view.setLayoutParams(margins);
        }
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        );
    }

    private LinearLayout.LayoutParams matchHeight(int dp) {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(dp));
    }

    private LinearLayout.LayoutParams wrap() {
        return new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        );
    }

    private LinearLayout.LayoutParams size(int width, int height) {
        return new LinearLayout.LayoutParams(width, height);
    }

    private FrameLayout.LayoutParams match() {
        return new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
        );
    }

    private String readableError(Exception error) {
        // Server-supplied text is attacker controlled and must never be shown verbatim (UI
        // spoofing). Only locally produced exception types are translated.
        if (error instanceof SubsonicClient.ServerError) {
            return "服务器拒绝了请求（错误码 " + ((SubsonicClient.ServerError) error).code + "）";
        }
        String message = error == null ? null : error.getMessage();
        if (message == null || Compat.isBlank(message)) return "未知错误";
        if (message.contains("Unable to resolve host")) return "找不到服务器，请检查地址和网络";
        if (message.contains("Connection refused")) return "服务器拒绝连接";
        if (message.contains("timeout") || message.contains("timed out")) return "连接超时";
        return "网络或服务器错误";
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    private void message(String title, String body) {
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setMessage(body)
                .setPositiveButton("知道了", null)
                .show();
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        state.putInt("active_tab", activeTab);
        state.putBoolean("player_open", playerDialog != null && playerDialog.isShowing());
        super.onSaveInstanceState(state);
    }

    @Override
    protected void onDestroy() {
        if (activeUpdateCancel != null) activeUpdateCancel.set(true);
        if (updateProgressDialog != null) updateProgressDialog.dismiss();
        if (supportAuthorDialog != null) supportAuthorDialog.dismiss();
        if (playerDialog != null) playerDialog.dismiss();
        main.removeCallbacksAndMessages(null);
        if (playback != null) playback.removeListener(this);
        if (bound) unbindService(connection);
        io.shutdownNow();
        images.shutdown();
        super.onDestroy();
    }
}
