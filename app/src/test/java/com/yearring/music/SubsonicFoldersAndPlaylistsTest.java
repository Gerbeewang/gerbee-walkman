package com.yearring.music;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.content.ComponentName;
import android.content.Intent;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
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
import org.robolectric.util.ReflectionHelpers;

import java.lang.reflect.Field;
import java.util.ArrayDeque;
import java.util.ArrayList;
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
    public void singleRootFilesystemServerUnwrapsIntoRealSubfoldersWithoutMixingSongs() throws Exception {
        server = new LoopbackSubsonicServer(uri -> {
            if (uri.contains("/getMusicFolders.view")) {
                return "{\"subsonic-response\":{\"status\":\"ok\",\"type\":\"gonic\","
                        + "\"musicFolders\":{\"musicFolder\":{\"id\":1,\"name\":\"Music Library\"}}}}";
            }
            if (uri.contains("/getIndexes.view")) {
                return "{\"subsonic-response\":{\"status\":\"ok\",\"type\":\"gonic\","
                        + "\"indexes\":{\"index\":["
                        + "{\"name\":\"C\",\"artist\":[{\"id\":101,\"name\":\"车载嗨曲\"}]},"
                        + "{\"name\":\"Y\",\"artist\":[{\"id\":102,\"name\":\"粤语老歌\"}]}"
                        + "]}}}";
            }
            if (uri.contains("/getMusicDirectory.view") && uri.contains("id=101")) {
                return "{\"subsonic-response\":{\"status\":\"ok\",\"type\":\"gonic\","
                        + "\"directory\":{\"id\":101,\"name\":\"车载嗨曲\",\"child\":["
                        + "{\"id\":201,\"title\":\"2026精选\",\"isDir\":true},"
                        + "{\"id\":9001,\"title\":\"一路向北\",\"artist\":\"周杰伦\",\"isDir\":false,\"duration\":295}"
                        + "]}}}";
            }
            if (uri.contains("/getMusicDirectory.view") && uri.contains("id=102")) {
                return "{\"subsonic-response\":{\"status\":\"ok\",\"type\":\"gonic\","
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
        assertTrue("Root should list folders instead of mixing all songs", root.songs.isEmpty());

        SubsonicClient.FolderView carDir = client.openFolderEntry(root.folders.get(0));
        assertEquals("车载嗨曲", carDir.title);
        assertEquals(1, carDir.folders.size());
        assertEquals("2026精选", carDir.folders.get(0).title);
        assertEquals(1, carDir.songs.size());
        assertEquals("9001", carDir.songs.get(0).id);
        assertEquals("一路向北", carDir.songs.get(0).title);

        SubsonicClient.FolderView cantoneseDir = client.openFolderEntry(root.folders.get(1));
        assertEquals(1, cantoneseDir.songs.size());
        assertEquals("9002", cantoneseDir.songs.get(0).id);
        assertEquals("海阔天空", cantoneseDir.songs.get(0).title);
    }

    @Test
    public void multiRootLibrariesStaySeparatedAndUseScopedSearch3() throws Exception {
        server = new LoopbackSubsonicServer(uri -> {
            if (uri.contains("/getMusicFolders.view")) {
                return "{\"subsonic-response\":{\"status\":\"ok\",\"type\":\"navidrome\","
                        + "\"musicFolders\":{\"musicFolder\":["
                        + "{\"id\":1,\"name\":\"华语流行\"},"
                        + "{\"id\":2,\"name\":\"纯音乐\"}"
                        + "]}}}";
            }
            if (uri.contains("/search3.view") && uri.contains("musicFolderId=1")) {
                return "{\"subsonic-response\":{\"status\":\"ok\",\"type\":\"navidrome\","
                        + "\"searchResult3\":{\"song\":["
                        + "{\"id\":\"s1\",\"title\":\"晴天\",\"artist\":\"周杰伦\",\"album\":\"叶惠美\"}"
                        + "]}}}";
            }
            if (uri.contains("/search3.view") && uri.contains("musicFolderId=2")) {
                return "{\"subsonic-response\":{\"status\":\"ok\",\"type\":\"navidrome\","
                        + "\"searchResult3\":{\"song\":["
                        + "{\"id\":\"s2\",\"title\":\"Summer\",\"artist\":\"久石让\",\"album\":\"菊次郎的夏天\"}"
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

        SubsonicClient.FolderView pop = client.openFolderEntry(roots.folders.get(0));
        assertEquals(1, pop.songs.size());
        assertEquals("晴天", pop.songs.get(0).title);

        SubsonicClient.FolderView instrumental = client.openFolderEntry(roots.folders.get(1));
        assertEquals(1, instrumental.songs.size());
        assertEquals("Summer", instrumental.songs.get(0).title);
    }

    @Test
    public void navidromeRealDiskPathsStripSharedMountPrefixAndBuildFolderHierarchy() throws Exception {
        server = new LoopbackSubsonicServer(uri -> {
            if (uri.contains("/getMusicFolders.view")) {
                return "{\"subsonic-response\":{\"status\":\"ok\",\"type\":\"navidrome\","
                        + "\"musicFolders\":{\"musicFolder\":{\"id\":1,\"name\":\"Music Library\"}}}}";
            }
            if (uri.contains("/search3.view")) {
                return "{\"subsonic-response\":{\"status\":\"ok\",\"type\":\"navidrome\","
                        + "\"searchResult3\":{\"song\":["
                        + "{\"id\":\"a1\",\"title\":\"晴天\",\"artist\":\"周杰伦\",\"album\":\"未知专辑\","
                        + "\"path\":\"/volume1/music/我的华语/周杰伦 - 晴天.flac\"},"
                        + "{\"id\":\"a2\",\"title\":\"夜曲\",\"artist\":\"周杰伦\",\"album\":\"未知专辑\","
                        + "\"path\":\"/volume1/music/我的华语/十一月的萧邦/夜曲.flac\"},"
                        + "{\"id\":\"b1\",\"title\":\"卡农\",\"artist\":\"Pachelbel\",\"album\":\"未知专辑\","
                        + "\"path\":\"/volume1/music/轻音乐收藏/卡农.flac\"}"
                        + "]}}}";
            }
            return "{\"subsonic-response\":{\"status\":\"ok\"}}";
        });

        SubsonicClient client = new SubsonicClient(
                new ServerConfig("http://127.0.0.1:" + server.port(), "u", "p", false));
        SubsonicClient.FolderView top = client.browseRootFolders();
        assertEquals("Real disk paths must not show simulated-path warning", "", top.hint);
        assertEquals(2, top.folders.size());
        assertEquals("我的华语", top.folders.get(0).title);
        assertEquals("轻音乐收藏", top.folders.get(1).title);

        SubsonicClient.FolderView chinese = client.openFolderEntry(top.folders.get(0));
        assertEquals(1, chinese.folders.size());
        assertEquals("十一月的萧邦", chinese.folders.get(0).title);
        assertEquals(1, chinese.songs.size());
        assertEquals("晴天", chinese.songs.get(0).title);
        assertEquals(2, chinese.recursiveSongs.size());
    }

    @Test
    public void serverPlaylistsSupportNumericIdsSingleEntryAndWriteOperations() throws Exception {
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

        client.createPlaylist("运动歌单", "5001");
        client.addSongToPlaylist("801", "5002");
        client.renamePlaylist("801", "新通勤歌单");
        client.deletePlaylist("801");

        assertTrue(calls.stream().anyMatch(u -> u.contains("/createPlaylist.view") && u.contains("songId=5001")));
        assertTrue(calls.stream().anyMatch(u -> u.contains("/updatePlaylist.view") && u.contains("songIdToAdd=5002")));
        assertTrue(calls.stream().anyMatch(u -> u.contains("/deletePlaylist.view") && u.contains("id=801")));
    }

    @Test
    public void staleInitialAllSongsLoadCannotOverwriteClickedFoldersOrPlaylistsInLibraryUi() throws Exception {
        server = new LoopbackSubsonicServer(uri -> {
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

            // Task #1 queued in io is the automatic initial allSongs() request.
            assertEquals(1, queueIo.size());
            Runnable slowInitialAllSongs = queueIo.poll();

            ViewGroup root = ReflectionHelpers.getField(activity, "root");
            View foldersTab = root.findViewWithTag("lib_tab_folders");
            assertNotNull(foldersTab);
            assertTrue(foldersTab.performClick());

            // Let the fast Music Folders request finish FIRST:
            assertEquals(1, queueIo.size());
            queueIo.poll().run();
            Shadows.shadowOf(Looper.getMainLooper()).idle();

            LinearLayout browser = root.findViewWithTag("library_browser");
            assertTrue(collectText(browser).contains("独立文件夹A"));
            assertTrue(collectText(browser).contains("独立文件夹B"));

            // Now let the slow initial allSongs() finish AFTER folders rendered:
            slowInitialAllSongs.run();
            Shadows.shadowOf(Looper.getMainLooper()).idle();

            String afterStaleFinish = collectText(browser);
            assertTrue("Folders must stay visible", afterStaleFinish.contains("独立文件夹A"));
            assertFalse("Stale allSongs() must NOT overwrite folders", afterStaleFinish.contains("混在一起的歌"));

            // Also verify switching to Server Playlists renders playlists cleanly:
            View playlistsTab = root.findViewWithTag("lib_tab_playlists");
            assertNotNull(playlistsTab);
            assertTrue(playlistsTab.performClick());
            queueIo.poll().run();
            Shadows.shadowOf(Looper.getMainLooper()).idle();

            String playlistViewText = collectText(browser);
            assertTrue(playlistViewText.contains("我的服务器歌单"));
        } finally {
            actCtrl.pause().stop().destroy();
            svc.destroy();
        }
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
