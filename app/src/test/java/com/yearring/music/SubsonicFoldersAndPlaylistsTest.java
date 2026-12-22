package com.yearring.music;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.Intent;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.util.ReflectionHelpers;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {28, 35})
@LooperMode(LooperMode.Mode.PAUSED)
public class SubsonicFoldersAndPlaylistsTest {
    private LoopbackSubsonicServer server;

    @After
    public void tearDown() {
        if (server != null) {
            server.close();
            server = null;
        }
    }

    @Test
    public void multiRootLibrariesShowOnlyRootFolderNamesAndFlattenSongsInside() throws Exception {
        List<String> calls = new ArrayList<>();
        server = new LoopbackSubsonicServer(uri -> {
            calls.add(uri);
            if (uri.contains("/getMusicFolders.view")) {
                return "{\"subsonic-response\":{\"status\":\"ok\",\"type\":\"gonic\","
                        + "\"musicFolders\":{\"musicFolder\":["
                        + "{\"id\":1,\"name\":\"华语流行\"},"
                        + "{\"id\":2,\"name\":\"纯音乐\"}"
                        + "]}}}";
            }
            if (uri.contains("/getIndexes.view")) {
                // Even if getIndexes returns artists, multi-root browsing must NEVER use it to show artist folders.
                return "{\"subsonic-response\":{\"status\":\"ok\",\"type\":\"gonic\","
                        + "\"indexes\":{\"index\":[{\"name\":\"Z\",\"artist\":[{\"id\":99,\"name\":\"周杰伦\",\"albumCount\":10}]}]}}}";
            }
            if (uri.contains("/search3.view") && uri.contains("musicFolderId=1")) {
                return "{\"subsonic-response\":{\"status\":\"ok\",\"type\":\"gonic\","
                        + "\"searchResult3\":{\"song\":["
                        + "{\"id\":\"s1\",\"title\":\"晴天\",\"artist\":\"周杰伦\",\"album\":\"叶惠美\",\"path\":\"周杰伦/叶惠美/晴天.flac\"},"
                        + "{\"id\":\"s2\",\"title\":\"十年\",\"artist\":\"陈奕迅\",\"album\":\"黑白灰\",\"path\":\"陈奕迅/黑白灰/十年.flac\"}"
                        + "]}}}";
            }
            if (uri.contains("/search3.view") && uri.contains("musicFolderId=2")) {
                return "{\"subsonic-response\":{\"status\":\"ok\",\"type\":\"gonic\","
                        + "\"searchResult3\":{\"song\":["
                        + "{\"id\":\"s3\",\"title\":\"Summer\",\"artist\":\"久石让\",\"album\":\"菊次郎的夏天\",\"path\":\"久石让/Summer.flac\"}"
                        + "]}}}";
            }
            return "{\"subsonic-response\":{\"status\":\"ok\"}}";
        });

        SubsonicClient client = new SubsonicClient(
                new ServerConfig("http://127.0.0.1:" + server.port(), "u", "p", false));
        SubsonicClient.FolderView roots = client.browseRootFolders();
        assertEquals(2, roots.folders.size());
        assertEquals("华语流行", roots.folders.get(0).title);
        assertEquals("纯音乐", roots.folders.get(1).title);
        assertTrue(roots.songs.isEmpty());

        SubsonicClient.FolderView pop = client.openFolderEntry(roots.folders.get(0));
        assertTrue("Opening a root folder must never show artist/album subfolders", pop.folders.isEmpty());
        assertEquals(2, pop.songs.size());
        assertEquals("晴天", pop.songs.get(0).title);
        assertEquals("十年", pop.songs.get(1).title);
        assertFalse("Must not call getIndexes when search3 returns folder songs",
                calls.stream().anyMatch(u -> u.contains("/getIndexes.view")));

        SubsonicClient.FolderView instrumental = client.openFolderEntry(roots.folders.get(1));
        assertTrue(instrumental.folders.isEmpty());
        assertEquals(1, instrumental.songs.size());
        assertEquals("Summer", instrumental.songs.get(0).title);
    }

    @Test
    public void singleMountWithRealDiskPathsListsOnlyRootFoldersAndFlattensNestedSongs() throws Exception {
        server = new LoopbackSubsonicServer(uri -> {
            if (uri.contains("/getMusicFolders.view")) {
                return "{\"subsonic-response\":{\"status\":\"ok\",\"type\":\"navidrome\","
                        + "\"musicFolders\":{\"musicFolder\":{\"id\":1,\"name\":\"Music Library\"}}}}";
            }
            if (uri.contains("/search3.view")) {
                return "{\"subsonic-response\":{\"status\":\"ok\",\"type\":\"navidrome\","
                        + "\"searchResult3\":{\"song\":["
                        + "{\"id\":\"a1\",\"title\":\"晴天\",\"artist\":\"周杰伦\",\"album\":\"叶惠美\","
                        + "\"path\":\"/volume1/music/我的华语/周杰伦 - 晴天.flac\"},"
                        + "{\"id\":\"a2\",\"title\":\"夜曲\",\"artist\":\"周杰伦\",\"album\":\"十一月的萧邦\","
                        + "\"path\":\"/volume1/music/我的华语/十一月的萧邦/夜曲.flac\"},"
                        + "{\"id\":\"b1\",\"title\":\"卡农\",\"artist\":\"Pachelbel\",\"album\":\"Canon\","
                        + "\"path\":\"/volume1/music/轻音乐收藏/卡农.flac\"}"
                        + "]}}}";
            }
            return "{\"subsonic-response\":{\"status\":\"ok\"}}";
        });

        SubsonicClient client = new SubsonicClient(
                new ServerConfig("http://127.0.0.1:" + server.port(), "u", "p", false));
        SubsonicClient.FolderView top = client.browseRootFolders();
        assertEquals("", top.hint);
        assertEquals(2, top.folders.size());
        assertEquals("我的华语", top.folders.get(0).title);
        assertEquals("2 首歌", top.folders.get(0).subtitle);
        assertEquals("轻音乐收藏", top.folders.get(1).title);
        assertEquals("1 首歌", top.folders.get(1).subtitle);

        SubsonicClient.FolderView chinese = client.openFolderEntry(top.folders.get(0));
        assertTrue("Nested subfolders inside root folder must be flattened", chinese.folders.isEmpty());
        assertEquals(2, chinese.songs.size());
        assertEquals("晴天", chinese.songs.get(0).title);
        assertEquals("夜曲", chinese.songs.get(1).title);
    }

    @Test
    public void singleMountTagServerWithRelativePathsUsesDiskRootsInsteadOfArtistIndexes() throws Exception {
        server = new LoopbackSubsonicServer(uri -> {
            if (uri.contains("/getMusicFolders.view")) {
                return "{\"subsonic-response\":{\"status\":\"ok\",\"type\":\"gonic\","
                        + "\"musicFolders\":{\"musicFolder\":{\"id\":1,\"name\":\"music\"}}}}";
            }
            if (uri.contains("/getIndexes.view")) {
                // Tag-mode Gonic/LMS returns Artists in getIndexes; client must NOT render these as folders!
                return "{\"subsonic-response\":{\"status\":\"ok\",\"type\":\"gonic\","
                        + "\"indexes\":{\"index\":["
                        + "{\"name\":\"B\",\"artist\":[{\"id\":11,\"name\":\"Beyond\",\"albumCount\":4}]},"
                        + "{\"name\":\"Z\",\"artist\":[{\"id\":12,\"name\":\"周杰伦\",\"albumCount\":12}]}"
                        + "]}}}";
            }
            if (uri.contains("/search3.view")) {
                return "{\"subsonic-response\":{\"status\":\"ok\",\"type\":\"gonic\","
                        + "\"searchResult3\":{\"song\":["
                        + "{\"id\":\"9001\",\"title\":\"一路向北\",\"artist\":\"周杰伦\",\"album\":\"J III\",\"path\":\"车载嗨曲/周杰伦/一路向北.mp3\"},"
                        + "{\"id\":\"9002\",\"title\":\"海阔天空\",\"artist\":\"Beyond\",\"album\":\"乐与怒\",\"path\":\"粤语老歌/海阔天空.flac\"}"
                        + "]}}}";
            }
            return "{\"subsonic-response\":{\"status\":\"ok\"}}";
        });

        SubsonicClient client = new SubsonicClient(
                new ServerConfig("http://127.0.0.1:" + server.port(), "u", "p", false));
        SubsonicClient.FolderView root = client.browseRootFolders();
        assertEquals(2, root.folders.size());
        assertEquals("车载嗨曲", root.folders.get(0).title);
        assertEquals("粤语老歌", root.folders.get(1).title);

        SubsonicClient.FolderView carSongs = client.openFolderEntry(root.folders.get(0));
        assertTrue(carSongs.folders.isEmpty());
        assertEquals(1, carSongs.songs.size());
        assertEquals("一路向北", carSongs.songs.get(0).title);
    }

    @Test
    public void navidromeWithoutReportRealPathAutoHydratesSecondLevelFoldersAndFlattensSongs() throws Exception {
        List<String> calls = new ArrayList<>();
        server = new LoopbackSubsonicServer(uri -> {
            calls.add(uri);
            if (uri.contains("/getMusicFolders.view")) {
                return "{\"subsonic-response\":{\"status\":\"ok\",\"type\":\"navidrome\","
                        + "\"musicFolders\":{\"musicFolder\":{\"id\":1,\"name\":\"Music Library\"}}}}";
            }
            if (uri.contains("/search3.view")) {
                // Default Navidrome with ReportRealPath=false sends simulated Artist/Album paths in Subsonic search3:
                return "{\"subsonic-response\":{\"status\":\"ok\",\"type\":\"navidrome\","
                        + "\"searchResult3\":{\"song\":["
                        + "{\"id\":\"n1\",\"title\":\"千里之外\",\"artist\":\"周杰伦 / 费玉清\","
                        + "\"displayAlbumArtist\":\"周杰伦\",\"album\":\"依然范特西\","
                        + "\"path\":\"周杰伦/依然范特西/05 - 千里之外.flac\"},"
                        + "{\"id\":\"n2\",\"title\":\"晴天\",\"artist\":\"周杰伦\","
                        + "\"displayAlbumArtist\":\"周杰伦\",\"album\":\"叶惠美\","
                        + "\"path\":\"周杰伦/叶惠美/03 - 晴天.flac\"},"
                        + "{\"id\":\"n3\",\"title\":\"海阔天空\",\"artist\":\"Beyond\",\"album\":\"乐与怒\","
                        + "\"path\":\"Beyond/乐与怒/01 - 海阔天空.flac\"}"
                        + "]}}}";
            }
            if (uri.equals("/auth/login")) {
                return "{\"id\":\"u1\",\"username\":\"u\",\"token\":\"nd-jwt-token\"}";
            }
            if (uri.startsWith("/api/song")) {
                // Navidrome native GET /api/song always returns real disk paths inside Music Library (/music):
                return "["
                        + "{\"id\":\"n1\",\"path\":\"我的华语歌单/周杰伦/05 - 千里之外.flac\"},"
                        + "{\"id\":\"n2\",\"path\":\"我的华语歌单/03 - 晴天.flac\"},"
                        + "{\"id\":\"n3\",\"path\":\"粤语经典歌单/Beyond/01 - 海阔天空.flac\"}"
                        + "]";
            }
            return "{\"subsonic-response\":{\"status\":\"ok\"}}";
        });

        SubsonicClient client = new SubsonicClient(
                new ServerConfig("http://127.0.0.1:" + server.port(), "u", "p", false));
        SubsonicClient.FolderView secondLevel = client.browseRootFolders();
        assertEquals("No Report Real Path warning should be needed when native /api/song succeeds",
                "", secondLevel.hint);
        assertEquals("Must skip outer Music Library and directly list second-level folders",
                2, secondLevel.folders.size());
        assertEquals("我的华语歌单", secondLevel.folders.get(0).title);
        assertEquals("2 首歌", secondLevel.folders.get(0).subtitle);
        assertEquals("粤语经典歌单", secondLevel.folders.get(1).title);
        assertEquals("1 首歌", secondLevel.folders.get(1).subtitle);

        SubsonicClient.FolderView chineseSongs = client.openFolderEntry(secondLevel.folders.get(0));
        assertTrue("Songs inside second-level folder must be completely flat", chineseSongs.folders.isEmpty());
        assertEquals(2, chineseSongs.songs.size());
        assertEquals("晴天", chineseSongs.songs.get(0).title);
        assertEquals("千里之外", chineseSongs.songs.get(1).title);

        // Second browseRootFolders() call must reuse cached JWT without logging in a second time:
        client.browseRootFolders();
        long loginCount = calls.stream().filter("/auth/login"::equals).count();
        assertEquals(1L, loginCount);
    }

    @Test
    public void singleOuterWrapperInRelativePathsUnwrapsDirectlyToSecondLevelFolders() throws Exception {
        server = new LoopbackSubsonicServer(uri -> {
            if (uri.contains("/getMusicFolders.view")) {
                return "{\"subsonic-response\":{\"status\":\"ok\",\"type\":\"gonic\","
                        + "\"musicFolders\":{\"musicFolder\":{\"id\":1,\"name\":\"Music Library\"}}}}";
            }
            if (uri.contains("/search3.view")) {
                return "{\"subsonic-response\":{\"status\":\"ok\",\"type\":\"gonic\","
                        + "\"searchResult3\":{\"song\":["
                        + "{\"id\":\"r1\",\"title\":\"一路向北\",\"artist\":\"周杰伦\",\"album\":\"J III\",\"path\":\"总音乐目录/车载歌单/周杰伦/一路向北.mp3\"},"
                        + "{\"id\":\"r2\",\"title\":\"Yellow\",\"artist\":\"Coldplay\",\"album\":\"Parachutes\",\"path\":\"总音乐目录/欧美歌单/Yellow.mp3\"}"
                        + "]}}}";
            }
            return "{\"subsonic-response\":{\"status\":\"ok\"}}";
        });

        SubsonicClient client = new SubsonicClient(
                new ServerConfig("http://127.0.0.1:" + server.port(), "u", "p", false));
        SubsonicClient.FolderView folders = client.browseRootFolders();
        assertEquals(2, folders.folders.size());
        assertEquals("车载歌单", folders.folders.get(0).title);
        assertEquals("欧美歌单", folders.folders.get(1).title);

        SubsonicClient.FolderView carSongs = client.openFolderEntry(folders.folders.get(0));
        assertTrue(carSongs.folders.isEmpty());
        assertEquals(1, carSongs.songs.size());
        assertEquals("一路向北", carSongs.songs.get(0).title);
    }

    @Test
    public void navidromeSimulatedArtistAlbumPathsNeverCreateFakeArtistFoldersWhenNativeApiUnavailable() throws Exception {
        server = new LoopbackSubsonicServer(uri -> {
            if (uri.contains("/getMusicFolders.view")) {
                return "{\"subsonic-response\":{\"status\":\"ok\",\"type\":\"navidrome\","
                        + "\"musicFolders\":{\"musicFolder\":{\"id\":1,\"name\":\"Music Library\"}}}}";
            }
            if (uri.contains("/search3.view")) {
                return "{\"subsonic-response\":{\"status\":\"ok\",\"type\":\"navidrome\","
                        + "\"searchResult3\":{\"song\":["
                        + "{\"id\":\"n1\",\"title\":\"千里之外\",\"artist\":\"周杰伦 / 费玉清\","
                        + "\"displayAlbumArtist\":\"周杰伦\",\"album\":\"依然范特西\","
                        + "\"path\":\"周杰伦/依然范特西/05 - 千里之外.flac\"},"
                        + "{\"id\":\"n2\",\"title\":\"合集金曲\",\"artist\":\"群星\",\"album\":\"2025精选\","
                        + "\"path\":\"Compilations/2025精选/01 - 合集金曲.mp3\"}"
                        + "]}}}";
            }
            if (uri.equals("/auth/login")) {
                return "{}";
            }
            return "{\"subsonic-response\":{\"status\":\"ok\"}}";
        });

        SubsonicClient client = new SubsonicClient(
                new ServerConfig("http://127.0.0.1:" + server.port(), "u", "p", false));
        SubsonicClient.FolderView root = client.browseRootFolders();
        assertEquals("Must never create fake artist folders when native API is unavailable",
                1, root.folders.size());
        assertEquals("Music Library", root.folders.get(0).title);
        assertTrue(root.hint.contains("Report Real Path"));

        SubsonicClient.FolderView opened = client.openFolderEntry(root.folders.get(0));
        assertTrue(opened.folders.isEmpty());
        assertEquals(2, opened.songs.size());
    }

    @Test
    public void legacyFilesystemServerWithoutSearch3ListsRootFoldersAndFlattensSubdirectories() throws Exception {
        server = new LoopbackSubsonicServer(uri -> {
            if (uri.contains("/getMusicFolders.view")) {
                return "{\"subsonic-response\":{\"status\":\"ok\",\"type\":\"subsonic\","
                        + "\"musicFolders\":{\"musicFolder\":{\"id\":1,\"name\":\"Music Library\"}}}}";
            }
            if (uri.contains("/search3.view")) {
                return "{\"subsonic-response\":{\"status\":\"ok\",\"type\":\"subsonic\",\"searchResult3\":{}}}";
            }
            if (uri.contains("/getIndexes.view")) {
                return "{\"subsonic-response\":{\"status\":\"ok\",\"type\":\"subsonic\","
                        + "\"indexes\":{\"index\":["
                        + "{\"name\":\"C\",\"artist\":[{\"id\":101,\"name\":\"车载嗨曲\"}]},"
                        + "{\"name\":\"Y\",\"artist\":[{\"id\":102,\"name\":\"粤语老歌\"}]}"
                        + "]}}}";
            }
            if (uri.contains("/getMusicDirectory.view") && uri.contains("id=101")) {
                return "{\"subsonic-response\":{\"status\":\"ok\",\"type\":\"subsonic\","
                        + "\"directory\":{\"id\":101,\"name\":\"车载嗨曲\",\"child\":["
                        + "{\"id\":201,\"title\":\"2026精选\",\"isDir\":true},"
                        + "{\"id\":9001,\"title\":\"一路向北\",\"artist\":\"周杰伦\",\"isDir\":false,\"duration\":295}"
                        + "]}}}";
            }
            if (uri.contains("/getMusicDirectory.view") && uri.contains("id=201")) {
                return "{\"subsonic-response\":{\"status\":\"ok\",\"type\":\"subsonic\","
                        + "\"directory\":{\"id\":201,\"name\":\"2026精选\",\"child\":["
                        + "{\"id\":9003,\"title\":\"夜的第七章\",\"artist\":\"周杰伦\",\"isDir\":false,\"duration\":228}"
                        + "]}}}";
            }
            if (uri.contains("/getMusicDirectory.view") && uri.contains("id=102")) {
                return "{\"subsonic-response\":{\"status\":\"ok\",\"type\":\"subsonic\","
                        + "\"directory\":{\"id\":102,\"name\":\"粤语老歌\",\"child\":["
                        + "{\"id\":9002,\"title\":\"海阔天空\",\"artist\":\"Beyond\",\"isDir\":false,\"duration\":326}"
                        + "]}}}";
            }
            return "{\"subsonic-response\":{\"status\":\"ok\"}}";
        });

        SubsonicClient client = new SubsonicClient(
                new ServerConfig("http://127.0.0.1:" + server.port(), "u", "p", false));
        SubsonicClient.FolderView root = client.browseRootFolders();
        assertEquals(2, root.folders.size());
        assertEquals("车载嗨曲", root.folders.get(0).title);
        assertEquals("粤语老歌", root.folders.get(1).title);

        SubsonicClient.FolderView carDir = client.openFolderEntry(root.folders.get(0));
        assertTrue("All songs inside root folder and nested subfolders must be flattened", carDir.folders.isEmpty());
        assertEquals(2, carDir.songs.size());
        assertEquals("一路向北", carDir.songs.get(0).title);
        assertEquals("夜的第七章", carDir.songs.get(1).title);
    }

    @Test
    public void serverPlaylistsAreStrictlyReadOnlyWithZeroServerMutatingMethods() throws Exception {
        List<String> calls = new ArrayList<>();
        server = new LoopbackSubsonicServer(uri -> {
            calls.add(uri);
            if (uri.contains("/getPlaylists.view")) {
                return "{\"subsonic-response\":{\"status\":\"ok\","
                        + "\"playlists\":{\"playlist\":{\"id\":801,\"name\":\"通勤歌单\",\"songCount\":1,\"owner\":\"gerbee\"}}}}";
            }
            if (uri.contains("/getPlaylist.view") && uri.contains("id=801")) {
                return "{\"subsonic-response\":{\"status\":\"ok\","
                        + "\"playlist\":{\"id\":801,\"name\":\"通勤歌单\","
                        + "\"entry\":{\"id\":5001,\"title\":\"七里香\",\"artist\":\"周杰伦\",\"duration\":299}}}}";
            }
            return "{\"subsonic-response\":{\"status\":\"ok\"}}";
        });

        SubsonicClient client = new SubsonicClient(
                new ServerConfig("http://127.0.0.1:" + server.port(), "u", "p", false));
        List<LibraryItem> playlists = client.playlists();
        assertEquals(1, playlists.size());
        assertEquals("801", playlists.get(0).id);
        assertEquals("通勤歌单", playlists.get(0).title);

        List<Song> tracks = client.playlistSongs("801");
        assertEquals(1, tracks.size());
        assertEquals("5001", tracks.get(0).id);
        assertEquals("七里香", tracks.get(0).title);

        List<String> methodNames = Arrays.stream(SubsonicClient.class.getDeclaredMethods())
                .map(Method::getName)
                .toList();
        assertFalse(methodNames.contains("createPlaylist"));
        assertFalse(methodNames.contains("addSongToPlaylist"));
        assertFalse(methodNames.contains("renamePlaylist"));
        assertFalse(methodNames.contains("deletePlaylist"));
        assertFalse(calls.stream().anyMatch(u ->
                u.contains("/createPlaylist.view")
                        || u.contains("/updatePlaylist.view")
                        || u.contains("/deletePlaylist.view")));
    }

    @Test
    public void libraryUiShowsReadOnlyPlaylistsFlatRootFoldersAndNoAddToServerPlaylistMenu() throws Exception {
        server = new LoopbackSubsonicServer(uri -> {
            if (uri.contains("/search3.view") && uri.contains("musicFolderId=1")) {
                return "{\"subsonic-response\":{\"status\":\"ok\","
                        + "\"searchResult3\":{\"song\":[{\"id\":\"f1-song\",\"title\":\"文件夹A里的歌\",\"artist\":\"周杰伦\"}]}}}";
            }
            if (uri.contains("/search3.view")) {
                return "{\"subsonic-response\":{\"status\":\"ok\","
                        + "\"searchResult3\":{\"song\":[{\"id\":\"mix-1\",\"title\":\"混在一起的歌\",\"artist\":\"歌手\"}]}}}";
            }
            if (uri.contains("/getMusicFolders.view")) {
                return "{\"subsonic-response\":{\"status\":\"ok\",\"type\":\"navidrome\","
                        + "\"musicFolders\":{\"musicFolder\":["
                        + "{\"id\":1,\"name\":\"独立文件夹A\"},{\"id\":2,\"name\":\"独立文件夹B\"}"
                        + "]}}}";
            }
            if (uri.contains("/getPlaylists.view")) {
                return "{\"subsonic-response\":{\"status\":\"ok\","
                        + "\"playlists\":{\"playlist\":[{\"id\":\"p1\",\"name\":\"我的服务器歌单\",\"songCount\":3}]}}}";
            }
            return "{\"subsonic-response\":{\"status\":\"ok\"}}";
        });

        ServiceController<PlaybackService> svc = Robolectric.buildService(PlaybackService.class).create();
        Shadows.shadowOf(RuntimeEnvironment.getApplication()).setComponentNameAndServiceForBindService(
                new ComponentName(RuntimeEnvironment.getApplication(), PlaybackService.class),
                svc.get().onBind(new Intent()));
        ActivityController<MainActivity> actCtrl = Robolectric.buildActivity(MainActivity.class);
        MainActivity activity = actCtrl.get();
        ManualExecutor queueIo = new ManualExecutor();
        Field ioField = MainActivity.class.getDeclaredField("io");
        ioField.setAccessible(true);
        ((ExecutorService) ioField.get(activity)).shutdownNow();
        ioField.set(activity, queueIo);

        try {
            actCtrl.create().start().resume().visible();
            ServerConfig cfg = new ServerConfig("http://127.0.0.1:" + server.port(), "u", "p", false);
            ReflectionHelpers.callInstanceMethod(activity, "setClient",
                    ReflectionHelpers.ClassParameter.from(ServerConfig.class, cfg));
            ReflectionHelpers.setField(activity, "activeTab", 1);
            ReflectionHelpers.callInstanceMethod(activity, "showMain");

            assertEquals(1, queueIo.size());
            Runnable slowInitialAllSongs = queueIo.poll();

            ViewGroup root = ReflectionHelpers.getField(activity, "root");
            View foldersTab = root.findViewWithTag("lib_tab_folders");
            assertNotNull(foldersTab);
            assertTrue(foldersTab.performClick());

            assertEquals(1, queueIo.size());
            queueIo.poll().run();
            Shadows.shadowOf(Looper.getMainLooper()).idle();

            LinearLayout browser = root.findViewWithTag("library_browser");
            assertTrue(collectText(browser).contains("独立文件夹A"));
            assertTrue(collectText(browser).contains("独立文件夹B"));

            // Stale allSongs() finishing late must NOT overwrite Music Folders:
            slowInitialAllSongs.run();
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertFalse(collectText(browser).contains("混在一起的歌"));

            // Clicking root folder "独立文件夹A" renders flat songs inside it:
            View folderARow = findRowContainingText(browser, "独立文件夹A");
            assertNotNull(folderARow);
            assertTrue(folderARow.performClick());
            queueIo.poll().run();
            Shadows.shadowOf(Looper.getMainLooper()).idle();

            String insideFolderText = collectText(browser);
            assertTrue(insideFolderText.contains("← 返回文件夹"));
            assertTrue(insideFolderText.contains("文件夹A里的歌"));

            // Long-pressing a song must NOT contain "加入服务器歌单":
            View songRow = browser.findViewWithTag("song:f1-song");
            assertNotNull(songRow);
            assertTrue(songRow.performLongClick());
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            AlertDialog menuDialog = ShadowAlertDialog.getLatestAlertDialog();
            assertNotNull(menuDialog);
            ListView listView = menuDialog.getListView();
            List<String> menuItems = new ArrayList<>();
            for (int i = 0; i < listView.getAdapter().getCount(); i++) {
                menuItems.add(String.valueOf(listView.getAdapter().getItem(i)));
            }
            assertFalse("Song menu must not offer adding to server playlist",
                    menuItems.contains("加入服务器歌单"));
            menuDialog.dismiss();

            // Switching to Server Playlists renders read-only playlists with NO "+ 新建歌单" button:
            View playlistsTab = root.findViewWithTag("lib_tab_playlists");
            assertNotNull(playlistsTab);
            assertTrue(playlistsTab.performClick());
            queueIo.poll().run();
            Shadows.shadowOf(Looper.getMainLooper()).idle();

            String playlistViewText = collectText(browser);
            assertTrue(playlistViewText.contains("我的服务器歌单"));
            assertNull("Server playlists view must not have a create button",
                    browser.findViewWithTag("create_server_playlist"));
            assertFalse(playlistViewText.contains("+ 新建歌单"));
        } finally {
            actCtrl.pause().stop().destroy();
            svc.destroy();
        }
    }

    private static View findRowContainingText(ViewGroup parent, String needle) {
        for (int i = 0; i < parent.getChildCount(); i++) {
            View child = parent.getChildAt(i);
            if (child.isClickable() && collectText(child).contains(needle)) {
                return child;
            }
            if (child instanceof ViewGroup group) {
                View nested = findRowContainingText(group, needle);
                if (nested != null) return nested;
            }
        }
        return null;
    }

    private static String collectText(View view) {
        StringBuilder sb = new StringBuilder();
        if (view instanceof TextView tv && tv.getText() != null) {
            sb.append(tv.getText()).append('\n');
        }
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                sb.append(collectText(group.getChildAt(i)));
            }
        }
        return sb.toString();
    }

    private static final class ManualExecutor extends AbstractExecutorService {
        private final Queue<Runnable> tasks = new ArrayDeque<>();
        private boolean shutdown;
        int size() { return tasks.size(); }
        Runnable poll() { return tasks.remove(); }
        @Override public void execute(Runnable command) { tasks.add(command); }
        @Override public void shutdown() { shutdown = true; }
        @Override public List<Runnable> shutdownNow() {
            shutdown = true;
            List<Runnable> rest = new ArrayList<>(tasks);
            tasks.clear();
            return rest;
        }
        @Override public boolean isShutdown() { return shutdown; }
        @Override public boolean isTerminated() { return shutdown && tasks.isEmpty(); }
        @Override public boolean awaitTermination(long timeout, TimeUnit unit) { return isTerminated(); }
    }
}
