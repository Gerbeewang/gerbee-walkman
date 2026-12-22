package com.yearring.music;

import android.net.Uri;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public final class SubsonicClient {
    public static final class ScanStatus {
        public final boolean scanning;
        public final int count;

        public ScanStatus(boolean scanning, int count) {
            this.scanning = scanning;
            this.count = count;
        }
    }

    /** Hierarchical directory node built from real or virtual relative file paths. */
    public static final class PathFolderNode {
        public final String name;
        private final Map<String, PathFolderNode> childMap = new LinkedHashMap<>();
        public final List<Song> songs = new ArrayList<>();

        PathFolderNode(String name) {
            this.name = name;
        }

        public List<PathFolderNode> subfolders() {
            return new ArrayList<>(childMap.values());
        }

        PathFolderNode getOrCreateChild(String childName) {
            PathFolderNode existing = childMap.get(childName);
            if (existing != null) return existing;
            PathFolderNode created = new PathFolderNode(childName);
            childMap.put(childName, created);
            return created;
        }

        public int totalSongCount() {
            int total = songs.size();
            for (PathFolderNode sub : childMap.values()) {
                total += sub.totalSongCount();
            }
            return total;
        }

        public List<Song> collectAllSongs() {
            List<Song> all = new ArrayList<>(songs);
            for (PathFolderNode sub : childMap.values()) {
                all.addAll(sub.collectAllSongs());
            }
            return all;
        }
    }

    /** One navigable folder row inside the Music Folders browser. */
    public static final class FolderEntry {
        public enum Kind {
            ROOT_LIBRARY,
            REMOTE_DIRECTORY,
            PATH_NODE
        }

        public final Kind kind;
        public final String id;
        public final String title;
        public final String subtitle;
        public final String coverArt;
        public final PathFolderNode pathNode;

        public FolderEntry(
                Kind kind,
                String id,
                String title,
                String subtitle,
                String coverArt,
                PathFolderNode pathNode
        ) {
            this.kind = kind;
            this.id = id == null ? "" : id;
            this.title = title == null ? "未命名文件夹" : title;
            this.subtitle = subtitle == null ? "" : subtitle;
            this.coverArt = coverArt == null ? "" : coverArt;
            this.pathNode = pathNode;
        }
    }

    /** Contents of a folder level: optional subfolders, direct songs, and optional recursive songs. */
    public static final class FolderView {
        public final String title;
        public final String hint;
        public final List<FolderEntry> folders;
        public final List<Song> songs;
        public final List<Song> recursiveSongs;

        public FolderView(
                String title,
                String hint,
                List<FolderEntry> folders,
                List<Song> songs,
                List<Song> recursiveSongs
        ) {
            this.title = title == null ? "音乐文件夹" : title;
            this.hint = hint == null ? "" : hint;
            this.folders = Collections.unmodifiableList(new ArrayList<>(folders));
            this.songs = Collections.unmodifiableList(new ArrayList<>(songs));
            this.recursiveSongs = Collections.unmodifiableList(new ArrayList<>(recursiveSongs));
        }
    }

    private static final String API_VERSION = "1.16.1";
    private static final String CLIENT_NAME = "GerbeeWalkman";
    private static final int ALBUM_PAGE_SIZE = 500;
    private static final int ALBUM_PAGE_LIMIT = 200;
    private static final int ALBUM_TOTAL_LIMIT = 50000;
    private static final int SONG_PAGE_SIZE = 500;
    private static final int SONG_PAGE_LIMIT = 200;
    /** Hard cap for any JSON control response; a Subsonic reply is normally a few KB. */
    private static final int MAX_RESPONSE_BYTES = 8 * 1024 * 1024;

    private final ServerConfig config;
    private final SecureRandom random = new SecureRandom();
    private volatile String lastServerType = "";
    private volatile String navidromeJwt = "";

    public SubsonicClient(ServerConfig config) {
        this.config = config;
    }

    public void ping() throws Exception {
        request("ping", Compat.mapOf());
    }

    public ScanStatus startScan() throws Exception {
        JSONObject response = request("startScan", Compat.mapOf());
        return scanStatus(response);
    }

    public ScanStatus getScanStatus() throws Exception {
        return scanStatus(request("getScanStatus", Compat.mapOf()));
    }

    public Song song(String id) throws Exception {
        if (id == null || Compat.isBlank(id)) throw new IllegalArgumentException("歌曲 ID 不能为空");
        JSONObject value = request("getSong", Compat.mapOf("id", id)).optJSONObject("song");
        if (value == null) throw new IllegalStateException("服务器没有返回歌曲元数据");
        Song song = Song.fromJson(value);
        if (!id.equals(song.id)) throw new IllegalStateException("服务器返回的歌曲 ID 不匹配");
        return song;
    }

    public List<Song> randomSongs(int size, Integer fromYear, Integer toYear, String genre) throws Exception {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("size", String.valueOf(Math.min(size, 100)));
        if (fromYear != null) params.put("fromYear", String.valueOf(fromYear));
        if (toYear != null) params.put("toYear", String.valueOf(toYear));
        if (genre != null && !Compat.isBlank(genre)) params.put("genre", genre);
        JSONObject response = request("getRandomSongs", params);
        return songs(response.optJSONObject("randomSongs"), "song");
    }

    public List<Song> starredSongs() throws Exception {
        JSONObject response = request("getStarred2", Compat.mapOf());
        return songs(response.optJSONObject("starred2"), "song");
    }

    public List<Song> search(String query) throws Exception {
        String clean = query == null ? "" : query.trim();
        if (Compat.isBlank(clean)) return Compat.listOf();
        List<Song> result = new ArrayList<>();
        LinkedHashSet<String> seen = new LinkedHashSet<>();
        addSongs(result, seen, searchByMethod("search3", "searchResult3", clean));
        if (result.isEmpty()) addSongs(result, seen, searchByMethod("search2", "searchResult2", clean));
        if (result.isEmpty()) addSongs(result, seen, localSearch(clean));
        return result;
    }

    public List<LibraryItem> artists() throws Exception {
        return artists(null);
    }

    private List<LibraryItem> artists(String musicFolderId) throws Exception {
        Map<String, String> params = new LinkedHashMap<>();
        if (musicFolderId != null && !Compat.isBlank(musicFolderId)) {
            params.put("musicFolderId", musicFolderId);
        }
        JSONObject response = request("getArtists", params);
        JSONObject artists = response.optJSONObject("artists");
        List<LibraryItem> result = new ArrayList<>();
        if (artists == null) return result;
        JSONArray indexes = asArray(artists, "index");
        for (int i = 0; i < indexes.length(); i++) {
            JSONObject index = indexes.optJSONObject(i);
            if (index == null) continue;
            JSONArray values = asArray(index, "artist");
            for (int j = 0; j < values.length(); j++) {
                JSONObject value = values.optJSONObject(j);
                if (value == null) continue;
                String id = jsonText(value, "id", "");
                if (Compat.isBlank(id)) continue;
                int count = value.optInt("albumCount");
                result.add(new LibraryItem(
                        LibraryItem.Type.ARTIST,
                        id,
                        jsonText(value, "name", "未知音乐人"),
                        count + " 张专辑",
                        jsonText(value, "coverArt", "")
                ));
            }
        }
        return result;
    }

    public List<LibraryItem> musicFolders() throws Exception {
        JSONObject response = request("getMusicFolders", Compat.mapOf());
        JSONObject folders = response.optJSONObject("musicFolders");
        List<LibraryItem> result = new ArrayList<>();
        if (folders == null) return result;
        JSONArray values = asArray(folders, "musicFolder");
        for (int i = 0; i < values.length(); i++) {
            JSONObject value = values.optJSONObject(i);
            if (value == null) continue;
            String id = jsonText(value, "id", "");
            String name = jsonText(value, "name", "未命名文件夹");
            result.add(new LibraryItem(
                    LibraryItem.Type.FOLDER,
                    id,
                    name,
                    "音乐文件夹",
                    ""
            ));
        }
        return result;
    }

    /**
     * Loads the top-level Music Folders view showing ONLY the server's root folder names.
     *
     * <ul>
     *   <li>When the server exposes multiple configured root music folders ({@code getMusicFolders}),
     *       lists those root folders directly.</li>
     *   <li>When the server mounts a single root directory (such as {@code /music} on NAS/Docker),
     *       extracts only the top-level root subdirectories on disk (never simulated Artist/Album
     *       tag folders). Opening any root folder always flattens all songs inside it.</li>
     * </ul>
     */
    public FolderView browseRootFolders() throws Exception {
        List<LibraryItem> roots = musicFolders();
        boolean isNavidrome = "navidrome".equalsIgnoreCase(lastServerType);

        if (roots.size() > 1) {
            List<FolderEntry> entries = new ArrayList<>();
            for (LibraryItem root : roots) {
                entries.add(new FolderEntry(
                        FolderEntry.Kind.ROOT_LIBRARY,
                        root.id,
                        root.title,
                        "根文件夹",
                        "",
                        null
                ));
            }
            return new FolderView("音乐文件夹", "", entries, Compat.listOf(), Compat.listOf());
        }

        String singleRootId = roots.isEmpty() ? null : roots.get(0).id;

        List<Song> viaSearch = Compat.listOf();
        try {
            viaSearch = searchAllSongs(singleRootId);
        } catch (Exception ignored) {
        }

        if (!viaSearch.isEmpty()) {
            boolean realPathsKnown = hasRealDiskPaths(viaSearch);
            if (!realPathsKnown && isNavidrome && !config.apiKey) {
                List<Song> hydrated = hydrateNavidromeRealPaths(viaSearch);
                if (hydrated != null) {
                    viaSearch = hydrated;
                    realPathsKnown = true;
                }
            }
            if (realPathsKnown) {
                PathFolderNode tree = buildPathTree(viaSearch);
                if (!tree.subfolders().isEmpty()) {
                    return rootFolderViewFromPathNode(tree, "音乐文件夹", "");
                }
            }
            if (!isNavidrome && countSongsWithPath(viaSearch) == 0) {
                FolderView indexedRoots = tryBrowseRealFilesystemRoots(singleRootId);
                if (indexedRoots != null) {
                    return indexedRoots;
                }
            }
            String hint = "";
            if (isNavidrome && !realPathsKnown) {
                hint = "提示：当前 Navidrome 仅配置了 1 个总目录，且默认隐藏了硬盘子文件夹路径。"
                        + "若要显示服务器根目录下的各个分类文件夹，请在 Navidrome 网页端「设置 → 播放器」找到 GerbeeWalkman 开启「报告真实路径（Report Real Path）」，"
                        + "或在 Navidrome「设置 → 媒体库」分别添加各个根目录。";
            }
            return singleRootFallbackView(roots, viaSearch, hint);
        }

        if (!isNavidrome) {
            FolderView indexedRoots = tryBrowseRealFilesystemRoots(singleRootId);
            if (indexedRoots != null) {
                return indexedRoots;
            }
        }

        List<Song> fallbackSongs = Compat.isNotBlank(singleRootId) ? songsInMusicFolder(singleRootId) : allSongs();
        boolean fallbackRealPaths = hasRealDiskPaths(fallbackSongs);
        if (!fallbackRealPaths && isNavidrome && !config.apiKey && !fallbackSongs.isEmpty()) {
            List<Song> hydrated = hydrateNavidromeRealPaths(fallbackSongs);
            if (hydrated != null) {
                fallbackSongs = hydrated;
                fallbackRealPaths = true;
            }
        }
        if (fallbackRealPaths) {
            PathFolderNode tree = buildPathTree(fallbackSongs);
            if (!tree.subfolders().isEmpty()) {
                return rootFolderViewFromPathNode(tree, "音乐文件夹", "");
            }
        }
        return singleRootFallbackView(roots, fallbackSongs, "");
    }

    private static FolderView singleRootFallbackView(List<LibraryItem> roots, List<Song> songs, String hint) {
        if (!roots.isEmpty()) {
            LibraryItem onlyRoot = roots.get(0);
            PathFolderNode node = new PathFolderNode(onlyRoot.title);
            node.songs.addAll(songs);
            FolderEntry entry = new FolderEntry(
                    FolderEntry.Kind.PATH_NODE,
                    onlyRoot.id,
                    onlyRoot.title,
                    songs.size() + " 首歌",
                    "",
                    node
            );
            return new FolderView("音乐文件夹", hint, Compat.listOf(entry), Compat.listOf(), songs);
        }
        return new FolderView("音乐文件夹", hint, Compat.listOf(), songs, songs);
    }

    private FolderView tryBrowseRealFilesystemRoots(String musicFolderId) {
        try {
            FolderView indexed = browseIndexes(musicFolderId, "音乐文件夹");
            if (indexed.folders.size() == 1 && indexed.songs.isEmpty()) {
                FolderEntry single = indexed.folders.get(0);
                FolderView inner = browseRemoteDirectory(single.id, single.title);
                if (!inner.folders.isEmpty() || !inner.songs.isEmpty()) {
                    indexed = inner;
                }
            }
            if (!indexed.folders.isEmpty() || !indexed.songs.isEmpty()) {
                List<FolderEntry> rootEntries = new ArrayList<>();
                for (FolderEntry f : indexed.folders) {
                    rootEntries.add(new FolderEntry(
                            FolderEntry.Kind.REMOTE_DIRECTORY,
                            f.id,
                            f.title,
                            "根文件夹",
                            "",
                            null
                    ));
                }
                return new FolderView("音乐文件夹", "", rootEntries, indexed.songs, indexed.songs);
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    /**
     * Opens a root folder and returns ALL songs inside it as a single flat list (zero subfolders).
     */
    public FolderView openFolderEntry(FolderEntry entry) throws Exception {
        if (entry == null) throw new IllegalArgumentException("文件夹条目不能为空");
        if (entry.kind == FolderEntry.Kind.PATH_NODE && entry.pathNode != null) {
            List<Song> flatSongs = entry.pathNode.collectAllSongs();
            return new FolderView(entry.title, "", Compat.listOf(), flatSongs, flatSongs);
        }
        if (entry.kind == FolderEntry.Kind.REMOTE_DIRECTORY) {
            List<Song> flatSongs = collectFlatRemoteDirectorySongs(entry.id);
            return new FolderView(entry.title, "", Compat.listOf(), flatSongs, flatSongs);
        }
        List<Song> flatSongs = songsInMusicFolder(entry.id);
        return new FolderView(entry.title, "", Compat.listOf(), flatSongs, flatSongs);
    }

    private List<Song> collectFlatRemoteDirectorySongs(String rootDirectoryId) throws Exception {
        if (Compat.isBlank(rootDirectoryId)) return Compat.listOf();
        List<Song> result = new ArrayList<>();
        LinkedHashSet<String> seenSongs = new LinkedHashSet<>();
        LinkedHashSet<String> visitedDirs = new LinkedHashSet<>();
        ArrayList<String> queue = new ArrayList<>();
        queue.add(rootDirectoryId);
        visitedDirs.add(rootDirectoryId);
        while (!queue.isEmpty() && visitedDirs.size() <= 500) {
            String dirId = queue.remove(0);
            FolderView sub = browseRemoteDirectory(dirId, "");
            addSongs(result, seenSongs, sub.songs);
            for (FolderEntry childDir : sub.folders) {
                if (Compat.isNotBlank(childDir.id) && visitedDirs.add(childDir.id)) {
                    queue.add(childDir.id);
                }
            }
        }
        return result;
    }

    public FolderView browseIndexes(String musicFolderId, String title) throws Exception {
        Map<String, String> params = new LinkedHashMap<>();
        if (Compat.isNotBlank(musicFolderId)) {
            params.put("musicFolderId", musicFolderId);
        }
        JSONObject response = request("getIndexes", params);
        JSONObject indexes = response.optJSONObject("indexes");
        if (indexes == null) {
            return new FolderView(title, "", Compat.listOf(), Compat.listOf(), Compat.listOf());
        }

        List<FolderEntry> folders = new ArrayList<>();
        LinkedHashSet<String> seenFolderIds = new LinkedHashSet<>();

        JSONArray shortcuts = asArray(indexes, "shortcut");
        for (int i = 0; i < shortcuts.length(); i++) {
            JSONObject sc = shortcuts.optJSONObject(i);
            if (sc == null) continue;
            String id = jsonText(sc, "id", "");
            if (Compat.isBlank(id) || !seenFolderIds.add(id)) continue;
            folders.add(new FolderEntry(
                    FolderEntry.Kind.REMOTE_DIRECTORY,
                    id,
                    firstNonBlank(jsonText(sc, "name", ""), jsonText(sc, "title", ""), "未命名文件夹"),
                    "文件夹",
                    jsonText(sc, "coverArt", ""),
                    null
            ));
        }

        JSONArray indexGroups = asArray(indexes, "index");
        for (int i = 0; i < indexGroups.length(); i++) {
            JSONObject group = indexGroups.optJSONObject(i);
            if (group == null) continue;
            JSONArray dirs = asArray(group, "artist");
            for (int j = 0; j < dirs.length(); j++) {
                JSONObject dir = dirs.optJSONObject(j);
                if (dir == null) continue;
                String id = jsonText(dir, "id", "");
                if (Compat.isBlank(id) || !seenFolderIds.add(id)) continue;
                String dirName = firstNonBlank(
                        jsonText(dir, "name", ""),
                        jsonText(dir, "title", ""),
                        "未命名文件夹"
                );
                int albumCount = dir.optInt("albumCount", -1);
                String sub = albumCount > 0 ? (albumCount + " 个子目录") : "文件夹";
                folders.add(new FolderEntry(
                        FolderEntry.Kind.REMOTE_DIRECTORY,
                        id,
                        dirName,
                        sub,
                        jsonText(dir, "coverArt", ""),
                        null
                ));
            }
        }

        List<Song> directSongs = new ArrayList<>();
        JSONArray children = asArray(indexes, "child");
        parseDirectoryChildren(children, folders, seenFolderIds, directSongs);

        return new FolderView(title, "", folders, directSongs, directSongs);
    }

    public FolderView browseRemoteDirectory(String directoryId, String fallbackTitle) throws Exception {
        if (Compat.isBlank(directoryId)) {
            throw new IllegalArgumentException("目录 ID 不能为空");
        }
        JSONObject response = request("getMusicDirectory", Compat.mapOf("id", directoryId));
        JSONObject dir = response.optJSONObject("directory");
        if (dir == null) {
            return new FolderView(fallbackTitle, "", Compat.listOf(), Compat.listOf(), Compat.listOf());
        }
        String title = firstNonBlank(jsonText(dir, "name", ""), fallbackTitle, "文件夹");
        List<FolderEntry> subfolders = new ArrayList<>();
        LinkedHashSet<String> seenIds = new LinkedHashSet<>();
        List<Song> directSongs = new ArrayList<>();
        parseDirectoryChildren(asArray(dir, "child"), subfolders, seenIds, directSongs);
        return new FolderView(title, "", subfolders, directSongs, directSongs);
    }

    private void parseDirectoryChildren(
            JSONArray children,
            List<FolderEntry> foldersOut,
            LinkedHashSet<String> seenFolderIds,
            List<Song> songsOut
    ) {
        for (int i = 0; i < children.length(); i++) {
            JSONObject child = children.optJSONObject(i);
            if (child == null || child.optBoolean("isVideo", false)) continue;
            if (child.optBoolean("isDir", false)) {
                String id = jsonText(child, "id", "");
                if (Compat.isBlank(id) || !seenFolderIds.add(id)) continue;
                String name = firstNonBlank(
                        jsonText(child, "title", ""),
                        jsonText(child, "name", ""),
                        jsonText(child, "album", ""),
                        "未命名文件夹"
                );
                int songCount = child.optInt("songCount", -1);
                String subtitle = songCount >= 0 ? (songCount + " 首歌") : "子文件夹";
                foldersOut.add(new FolderEntry(
                        FolderEntry.Kind.REMOTE_DIRECTORY,
                        id,
                        name,
                        subtitle,
                        jsonText(child, "coverArt", ""),
                        null
                ));
            } else {
                Song parsed = Song.fromJson(child);
                if (Compat.isNotBlank(parsed.id)) {
                    songsOut.add(parsed);
                }
            }
        }
    }

    static FolderView rootFolderViewFromPathNode(PathFolderNode node, String title, String hint) {
        List<FolderEntry> entries = new ArrayList<>();
        for (PathFolderNode sub : node.subfolders()) {
            int totalSongs = sub.totalSongCount();
            entries.add(new FolderEntry(
                    FolderEntry.Kind.PATH_NODE,
                    sub.name,
                    sub.name,
                    totalSongs + " 首歌",
                    "",
                    sub
            ));
        }
        return new FolderView(title, hint, entries, node.songs, node.collectAllSongs());
    }

    static PathFolderNode buildPathTree(List<Song> songs) {
        PathFolderNode root = new PathFolderNode("音乐文件夹");
        if (songs == null) return root;
        for (Song song : songs) {
            if (song == null || Compat.isBlank(song.id)) continue;
            List<String> dirParts = extractDirectoryParts(song.path);
            if (dirParts.isEmpty()) {
                root.songs.add(song);
                continue;
            }
            PathFolderNode cursor = root;
            for (String part : dirParts) {
                cursor = cursor.getOrCreateChild(part);
            }
            cursor.songs.add(song);
        }
        // Always skip any single outer root directory wrapper (such as "/volume1/music/", "/music/",
        // or a single top-level library directory) so the view directly lists the second-level
        // categorized folders.
        while (root.songs.isEmpty()
                && root.subfolders().size() == 1
                && !root.subfolders().get(0).subfolders().isEmpty()) {
            root = root.subfolders().get(0);
        }
        return root;
    }

    /**
     * Read-only hydration of real disk relative paths from Navidrome's native {@code GET /api/song}
     * endpoint when Subsonic {@code ReportRealPath} is off on the server. Never modifies server state.
     */
    private List<Song> hydrateNavidromeRealPaths(List<Song> songs) {
        if (songs == null || songs.isEmpty()) return null;
        try {
            Map<String, String> realPaths = fetchNavidromeNativeSongPaths();
            if (realPaths.isEmpty()) return null;
            List<Song> updated = new ArrayList<>(songs.size());
            int matched = 0;
            for (Song song : songs) {
                String realPath = realPaths.get(song.id);
                if (Compat.isNotBlank(realPath)) {
                    updated.add(song.withPath(realPath));
                    matched++;
                } else {
                    updated.add(song);
                }
            }
            return matched > 0 ? updated : null;
        } catch (Exception ignored) {
            return null;
        }
    }

    private Map<String, String> fetchNavidromeNativeSongPaths() throws Exception {
        String token = navidromeJwt;
        if (Compat.isBlank(token)) {
            token = navidromeLogin();
        }
        if (Compat.isBlank(token)) {
            return Compat.mapOf();
        }
        Map<String, String> pathsById = new LinkedHashMap<>();
        int offset = 0;
        int pages = 0;
        boolean retriedAuth = false;
        while (pages < SONG_PAGE_LIMIT) {
            NavidromePageResult page = requestNavidromeSongPage(token, offset, offset + SONG_PAGE_SIZE);
            if (page.unauthorized) {
                if (retriedAuth) {
                    navidromeJwt = "";
                    return Compat.mapOf();
                }
                retriedAuth = true;
                navidromeJwt = "";
                token = navidromeLogin();
                if (Compat.isBlank(token)) return Compat.mapOf();
                continue;
            }
            JSONArray arr = page.items;
            if (arr == null || arr.length() == 0) {
                break;
            }
            int before = pathsById.size();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject item = arr.optJSONObject(i);
                if (item == null) continue;
                String id = jsonText(item, "id", "");
                String path = jsonText(item, "path", "");
                if (Compat.isNotBlank(id) && Compat.isNotBlank(path)) {
                    pathsById.put(id, path);
                }
            }
            pages++;
            if (arr.length() < SONG_PAGE_SIZE || (pathsById.size() == before && offset > 0)) {
                break;
            }
            offset += arr.length();
        }
        return pathsById;
    }

    private String navidromeLogin() throws Exception {
        if (config.apiKey || Compat.isBlank(config.username) || Compat.isBlank(config.secret)) {
            return "";
        }
        HttpURLConnection conn = (HttpURLConnection) new URL(config.baseUrl + "/auth/login").openConnection();
        conn.setConnectTimeout(10000);
        conn.setReadTimeout(15000);
        conn.setInstanceFollowRedirects(false);
        conn.setRequestMethod("POST");
        conn.setDoOutput(true);
        conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
        conn.setRequestProperty("Accept", "application/json");
        conn.setRequestProperty("User-Agent", CLIENT_NAME + "/1.0");

        JSONObject payload = new JSONObject();
        payload.put("username", config.username);
        payload.put("password", config.secret);
        byte[] outBytes = payload.toString().getBytes(StandardCharsets.UTF_8);
        conn.setFixedLengthStreamingMode(outBytes.length);
        try (OutputStream os = conn.getOutputStream()) {
            os.write(outBytes);
        }

        int status = conn.getResponseCode();
        if (status < 200 || status >= 300) {
            conn.disconnect();
            return "";
        }
        InputStream stream = conn.getInputStream();
        if (stream == null) {
            conn.disconnect();
            return "";
        }
        String body;
        try (InputStream in = stream) {
            body = readLimited(in, MAX_RESPONSE_BYTES);
        } finally {
            conn.disconnect();
        }
        if (Compat.isBlank(body)) return "";
        JSONObject json = new JSONObject(body);
        String token = jsonText(json, "token", "");
        if (Compat.isNotBlank(token)) {
            navidromeJwt = token;
        }
        return token;
    }

    private static final class NavidromePageResult {
        final boolean unauthorized;
        final JSONArray items;

        NavidromePageResult(boolean unauthorized, JSONArray items) {
            this.unauthorized = unauthorized;
            this.items = items;
        }
    }

    private NavidromePageResult requestNavidromeSongPage(String token, int start, int end) throws Exception {
        String pageUrl = Uri.parse(config.baseUrl + "/api/song").buildUpon()
                .appendQueryParameter("_start", String.valueOf(start))
                .appendQueryParameter("_end", String.valueOf(end))
                .appendQueryParameter("_sort", "path")
                .appendQueryParameter("_order", "ASC")
                .build()
                .toString();
        HttpURLConnection conn = (HttpURLConnection) new URL(pageUrl).openConnection();
        conn.setConnectTimeout(10000);
        conn.setReadTimeout(20000);
        conn.setInstanceFollowRedirects(false);
        conn.setRequestMethod("GET");
        conn.setRequestProperty("Accept", "application/json");
        conn.setRequestProperty("User-Agent", CLIENT_NAME + "/1.0");
        conn.setRequestProperty("X-ND-Authorization", "Bearer " + token);

        int status = conn.getResponseCode();
        if (status == 401) {
            conn.disconnect();
            return new NavidromePageResult(true, null);
        }
        if (status < 200 || status >= 300) {
            conn.disconnect();
            throw new IllegalStateException("Navidrome native API HTTP " + status);
        }
        String refreshed = conn.getHeaderField("X-ND-Authorization");
        if (Compat.isNotBlank(refreshed)) {
            navidromeJwt = refreshed.trim();
        }
        InputStream stream = conn.getInputStream();
        if (stream == null) {
            conn.disconnect();
            return new NavidromePageResult(false, new JSONArray());
        }
        String body;
        try (InputStream in = stream) {
            body = readLimited(in, MAX_RESPONSE_BYTES);
        } finally {
            conn.disconnect();
        }
        if (body == null) {
            throw new IllegalStateException("服务器响应过大");
        }
        return new NavidromePageResult(false, new JSONArray(body));
    }

    private static int countSongsWithPath(List<Song> songs) {
        if (songs == null) return 0;
        int count = 0;
        for (Song song : songs) {
            if (song != null && Compat.isNotBlank(song.path)) count++;
        }
        return count;
    }

    static boolean hasRealDiskPaths(List<Song> songs) {
        if (songs == null || songs.isEmpty()) return false;
        int withPath = 0;
        int nonSimulated = 0;
        for (Song song : songs) {
            if (song == null || Compat.isBlank(song.path)) continue;
            withPath++;
            if (isAbsoluteDiskPath(song.path)) {
                return true;
            }
            if (!looksLikeSimulatedTagPath(song)) {
                nonSimulated++;
            }
        }
        if (withPath == 0) return false;
        return nonSimulated * 2 > withPath;
    }

    private static boolean isAbsoluteDiskPath(String rawPath) {
        if (Compat.isBlank(rawPath)) return false;
        String raw = rawPath.trim();
        return raw.startsWith("/") || raw.startsWith("\\") || raw.contains(":\\") || raw.contains(":/");
    }

    private static boolean looksLikeSimulatedTagPath(Song song) {
        String raw = song.path.trim();
        if (isAbsoluteDiskPath(raw)) {
            return false;
        }
        List<String> dirs = extractDirectoryParts(raw);
        if (dirs.size() != 2) {
            return false;
        }
        String dir0 = normalizeTagComparison(dirs.get(0));
        String dir1 = normalizeTagComparison(dirs.get(1));
        if (Compat.isBlank(dir0) || Compat.isBlank(dir1)) {
            return false;
        }
        String artist = normalizeTagComparison(song.artist);
        String albumArtist = normalizeTagComparison(song.albumArtist);
        String album = normalizeTagComparison(song.album);

        boolean artistMatch = (Compat.isNotBlank(artist) && (dir0.equals(artist) || artist.contains(dir0)))
                || (Compat.isNotBlank(albumArtist) && (dir0.equals(albumArtist) || albumArtist.contains(dir0)))
                || "unknownartist".equals(dir0)
                || "variousartists".equals(dir0)
                || "compilations".equals(dir0);
        boolean albumMatch = (Compat.isNotBlank(album) && (dir1.equals(album) || album.contains(dir1) || dir1.contains(album)))
                || "unknownalbum".equals(dir1);
        return artistMatch && albumMatch;
    }

    private static String normalizeTagComparison(String text) {
        if (Compat.isBlank(text)) return "";
        StringBuilder out = new StringBuilder();
        String lower = text.toLowerCase(Locale.ROOT);
        for (int i = 0; i < lower.length(); i++) {
            char c = lower.charAt(i);
            if (Character.isLetterOrDigit(c)) out.append(c);
        }
        return out.toString();
    }

    private static List<String> extractDirectoryParts(String rawPath) {
        if (Compat.isBlank(rawPath)) return Compat.listOf();
        String normalized = rawPath.replace('\\', '/').trim();
        String[] tokens = normalized.split("/");
        List<String> dirs = new ArrayList<>();
        // Last non-empty token is the filename; preceding non-empty tokens are folders.
        int lastNonEmpty = -1;
        for (int i = tokens.length - 1; i >= 0; i--) {
            if (!Compat.isBlank(tokens[i])) {
                lastNonEmpty = i;
                break;
            }
        }
        for (int i = 0; i < lastNonEmpty; i++) {
            String part = tokens[i].trim();
            if (Compat.isBlank(part) || ".".equals(part) || part.endsWith(":")) continue;
            dirs.add(part);
        }
        return dirs;
    }

    public List<LibraryItem> artistAlbums(String artistId) throws Exception {
        JSONObject artist = request("getArtist", Compat.mapOf("id", artistId)).optJSONObject("artist");
        return albumItems(artist == null ? null : asArray(artist, "album"));
    }

    public List<LibraryItem> albums(int offset, int size) throws Exception {
        return albums(offset, size, null);
    }

    private List<LibraryItem> albums(int offset, int size, String musicFolderId) throws Exception {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("type", "alphabeticalByArtist");
        params.put("offset", String.valueOf(offset));
        params.put("size", String.valueOf(Math.min(size, 500)));
        if (musicFolderId != null && !Compat.isBlank(musicFolderId)) {
            params.put("musicFolderId", musicFolderId);
        }
        JSONObject response = request("getAlbumList2", params);
        JSONObject list = response.optJSONObject("albumList2");
        return albumItems(list == null ? null : asArray(list, "album"));
    }

    public List<LibraryItem> allAlbums() throws Exception {
        return allAlbums(null);
    }

    private List<LibraryItem> allAlbums(String musicFolderId) throws Exception {
        List<LibraryItem> result = new ArrayList<>();
        int offset = 0;
        int pages = 0;
        while (true) {
            List<LibraryItem> page = albums(offset, ALBUM_PAGE_SIZE, musicFolderId);
            result.addAll(page);
            pages++;
            // A hostile or broken server can ignore the offset and return a full page forever.
            // Bound the total work instead of trusting "a short page means the end".
            if (page.size() < ALBUM_PAGE_SIZE) return result;
            if (pages >= ALBUM_PAGE_LIMIT || result.size() >= ALBUM_TOTAL_LIMIT) return result;
            int previous = offset;
            offset += page.size();
            if (offset <= previous) return result;
        }
    }

    public List<Song> songsInMusicFolder(String musicFolderId) throws Exception {
        if (Compat.isBlank(musicFolderId)) return allSongs();
        try {
            List<Song> viaSearch = searchAllSongs(musicFolderId);
            if (!viaSearch.isEmpty()) return viaSearch;
        } catch (Exception ignored) {
        }

        List<Song> result = new ArrayList<>();
        LinkedHashSet<String> seen = new LinkedHashSet<>();
        try {
            FolderView rootView = browseIndexes(musicFolderId, "");
            addSongs(result, seen, rootView.songs);
            LinkedHashSet<String> visitedDirs = new LinkedHashSet<>();
            ArrayList<String> queue = new ArrayList<>();
            for (FolderEntry entry : rootView.folders) {
                if (Compat.isNotBlank(entry.id) && visitedDirs.add(entry.id)) queue.add(entry.id);
            }
            while (!queue.isEmpty() && visitedDirs.size() <= 500) {
                String dirId = queue.remove(0);
                FolderView sub = browseRemoteDirectory(dirId, "");
                addSongs(result, seen, sub.songs);
                for (FolderEntry childDir : sub.folders) {
                    if (Compat.isNotBlank(childDir.id) && visitedDirs.add(childDir.id)) queue.add(childDir.id);
                }
            }
            if (!result.isEmpty()) return result;
        } catch (Exception ignored) {
        }

        for (LibraryItem album : allAlbums(musicFolderId)) {
            addSongs(result, seen, albumSongs(album.id));
        }
        return result;
    }

    public List<Song> musicFolderSongs(String musicFolderId) throws Exception {
        return songsInMusicFolder(musicFolderId);
    }

    public List<Song> allSongs() throws Exception {
        try {
            List<Song> paged = searchAllSongs(null);
            if (!paged.isEmpty()) return paged;
        } catch (Exception ignored) {
            // Older servers may reject an empty search query; fall back to album traversal.
        }
        List<Song> result = new ArrayList<>();
        LinkedHashSet<String> seen = new LinkedHashSet<>();
        for (LibraryItem album : allAlbums()) {
            addSongs(result, seen, albumSongs(album.id));
        }
        return result;
    }

    private List<Song> searchAllSongs(String musicFolderId) throws Exception {
        List<Song> paged = new ArrayList<>();
        LinkedHashSet<String> pagedIds = new LinkedHashSet<>();
        int offset = 0;
        int pages = 0;
        while (pages < SONG_PAGE_LIMIT) {
            Map<String, String> params = new LinkedHashMap<>();
            params.put("query", "");
            params.put("artistCount", "0");
            params.put("albumCount", "0");
            params.put("songCount", String.valueOf(SONG_PAGE_SIZE));
            params.put("songOffset", String.valueOf(offset));
            if (Compat.isNotBlank(musicFolderId)) {
                params.put("musicFolderId", musicFolderId);
            }
            JSONObject response = request("search3", params);
            List<Song> page = songs(response.optJSONObject("searchResult3"), "song");
            int added = 0;
            for (Song song : page) {
                if (Compat.isNotBlank(song.id) && pagedIds.add(song.id)) {
                    paged.add(song);
                    added++;
                }
            }
            pages++;
            if (page.size() < SONG_PAGE_SIZE || added == 0) return paged;
            offset += page.size();
        }
        return paged;
    }

    public List<Song> albumSongs(String albumId) throws Exception {
        JSONObject album = request("getAlbum", Compat.mapOf("id", albumId)).optJSONObject("album");
        return songs(album, "song");
    }

    public List<LibraryItem> playlists() throws Exception {
        JSONObject response = request("getPlaylists", Compat.mapOf());
        Object rawContainer = response.opt("playlists");
        JSONArray values;
        if (rawContainer instanceof JSONObject playlistsObj) {
            values = asArray(playlistsObj, "playlist");
        } else if (rawContainer instanceof JSONArray arr) {
            values = arr;
        } else {
            return Compat.listOf();
        }
        List<LibraryItem> result = new ArrayList<>();
        for (int i = 0; i < values.length(); i++) {
            JSONObject value = values.optJSONObject(i);
            if (value == null) continue;
            String id = jsonText(value, "id", "");
            if (Compat.isBlank(id)) continue;
            String name = jsonText(value, "name", "未命名歌单");
            int songCount = value.optInt("songCount", 0);
            String owner = jsonText(value, "owner", "");
            String subtitle = Compat.isBlank(owner)
                    ? (songCount + " 首歌")
                    : (songCount + " 首 · " + owner);
            result.add(new LibraryItem(
                    LibraryItem.Type.PLAYLIST,
                    id,
                    name,
                    subtitle,
                    jsonText(value, "coverArt", "")
            ));
        }
        return result;
    }

    public List<Song> playlistSongs(String playlistId) throws Exception {
        if (Compat.isBlank(playlistId)) {
            throw new IllegalArgumentException("歌单 ID 不能为空");
        }
        JSONObject response = request("getPlaylist", Compat.mapOf("id", playlistId));
        JSONObject playlist = response.optJSONObject("playlist");
        if (playlist == null) return Compat.listOf();
        List<Song> entries = songs(playlist, "entry");
        if (entries.isEmpty()) {
            entries = songs(playlist, "song");
        }
        return entries;
    }

    public void setStarred(String songId, boolean starred) throws Exception {
        request(starred ? "star" : "unstar", Compat.mapOf("id", songId));
    }

    public String lyrics(Song song) throws Exception {
        LyricsDocument document = lyricsDocument(song);
        StringBuilder text = new StringBuilder();
        for (LyricsDocument.Line line : document.lines) text.append(line.text).append('\n');
        return text.toString().trim();
    }

    public LyricsDocument lyricsDocument(Song song) throws Exception {
        try {
            JSONObject response = request("getLyricsBySongId", Compat.mapOf("id", song.id));
            JSONObject list = response.optJSONObject("lyricsList");
            if (list != null) {
                JSONArray tracks = asArray(list, "structuredLyrics");
                if (tracks.length() > 0) {
                    JSONObject selected = tracks.optJSONObject(0);
                    for (int i = 0; i < tracks.length(); i++) {
                        JSONObject candidate = tracks.optJSONObject(i);
                        if (candidate != null && "main".equals(candidate.optString("kind", "main"))) {
                            selected = candidate;
                            break;
                        }
                    }
                    if (selected != null) {
                        JSONArray lines = asArray(selected, "line");
                        if (lines.length() > 0) {
                            List<LyricsDocument.Line> parsed = new ArrayList<>();
                            for (int i = 0; i < lines.length(); i++) {
                                Object lineValue = lines.opt(i);
                                if (lineValue instanceof JSONObject line) {
                                    String value = line.optString("value");
                                    if (!Compat.isBlank(value)) {
                                        parsed.add(new LyricsDocument.Line(line.optLong("start"), value));
                                    }
                                } else if (lineValue instanceof String line) {
                                    if (!Compat.isBlank(line)) parsed.add(new LyricsDocument.Line(i * 4000L, line));
                                }
                            }
                            if (!parsed.isEmpty()) {
                                return new LyricsDocument(parsed, selected.optBoolean("synced"));
                            }
                        }
                    }
                }
            }
        } catch (Exception ignored) {
            // Older servers use the legacy artist/title endpoint below.
        }
        JSONObject response = request("getLyrics", Compat.mapOf("artist", song.artist, "title", song.title));
        JSONObject lyrics = response.optJSONObject("lyrics");
        return lyrics == null
                ? LyricsDocument.empty()
                : LyricsFetcher.fromPlainText(lyrics.optString("value"));
    }

    public String streamUrl(Song song) {
        return url("stream", Compat.mapOf(
                "id", song.id,
                "format", "raw",
                "estimateContentLength", "true"
        ));
    }

    public String compatibleStreamUrl(Song song) {
        return url("stream", Compat.mapOf(
                "id", song.id,
                "format", "mp3",
                "maxBitRate", "320",
                "estimateContentLength", "true"
        ));
    }

    public String coverUrl(Song song, int size) {
        return coverUrl(song.coverArt, size);
    }

    public String coverUrl(String coverArt, int size) {
        if (coverArt == null || Compat.isBlank(coverArt)) return "";
        return url("getCoverArt", Compat.mapOf("id", coverArt, "size", String.valueOf(size)));
    }

    public void scrobble(String songId, boolean submission) {
        new Thread(() -> {
            try {
                request("scrobble", Compat.mapOf(
                        "id", songId,
                        "submission", String.valueOf(submission)
                ));
            } catch (Exception ignored) {
            }
        }, "year-ring-scrobble").start();
    }

    private JSONObject request(String method, Map<String, String> params) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) new URL(url(method, params)).openConnection();
        connection.setConnectTimeout(12000);
        connection.setReadTimeout(20000);
        connection.setInstanceFollowRedirects(false);
        connection.setRequestProperty("Accept", "application/json");
        connection.setRequestProperty("User-Agent", CLIENT_NAME + "/1.0");
        int status = connection.getResponseCode();
        if (status >= 300 && status < 400) {
            // Following a redirect turns the configured server into an open proxy (e.g. to localhost).
            connection.disconnect();
            throw new IllegalStateException("服务器返回了重定向，已拒绝跟随");
        }
        InputStream stream = status >= 400 ? connection.getErrorStream() : connection.getInputStream();
        if (stream == null) {
            connection.disconnect();
            throw new IllegalStateException("服务器没有返回内容");
        }
        String body;
        try (InputStream input = stream) {
            body = readLimited(input, MAX_RESPONSE_BYTES);
        } finally {
            connection.disconnect();
        }
        if (body == null) throw new IllegalStateException("服务器响应过大");
        JSONObject root = new JSONObject(body).optJSONObject("subsonic-response");
        if (root == null) throw new IllegalStateException("服务器响应格式无法识别");
        String type = jsonText(root, "type", "");
        if (Compat.isNotBlank(type)) {
            lastServerType = type;
        }
        if (!"ok".equalsIgnoreCase(root.optString("status"))) {
            JSONObject error = root.optJSONObject("error");
            throw new ServerError(error == null ? 0 : error.optInt("code", 0));
        }
        return root;
    }

    /** Reads at most {@code limit} bytes; returns null when the body exceeds the limit. */
    private static String readLimited(InputStream input, int limit) throws Exception {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int read;
        while ((read = input.read(buffer)) != -1) {
            if (out.size() + read > limit) return null;
            out.write(buffer, 0, read);
        }
        return out.toString("UTF-8");
    }

    /**
     * A server-side error. The message from the server is never shown verbatim: it is attacker
     * controlled and could be used to spoof UI text (phishing).
     */
    public static final class ServerError extends Exception {
        public final int code;

        ServerError(int code) {
            super("服务器请求失败（错误码 " + code + "）");
            this.code = code;
        }
    }

    private String url(String method, Map<String, String> params) {
        // config.baseUrl is already normalized (no trailing slash, no query/fragment), so building
        // the path by hand keeps "/rest/<method>.view" out of a query or fragment.
        Uri.Builder builder = Uri.parse(config.baseUrl + "/rest/" + method + ".view").buildUpon()
                .appendQueryParameter("v", API_VERSION)
                .appendQueryParameter("c", CLIENT_NAME)
                .appendQueryParameter("f", "json");
        if (config.apiKey) {
            builder.appendQueryParameter("apiKey", config.secret);
        } else {
            String salt = salt();
            builder.appendQueryParameter("u", config.username)
                    .appendQueryParameter("t", md5(config.secret + salt))
                    .appendQueryParameter("s", salt);
        }
        for (Map.Entry<String, String> entry : params.entrySet()) {
            builder.appendQueryParameter(entry.getKey(), entry.getValue());
        }
        return builder.build().toString();
    }

    private List<Song> songs(JSONObject parent, String key) {
        List<Song> result = new ArrayList<>();
        if (parent == null) return result;
        JSONArray values = asArray(parent, key);
        for (int i = 0; i < values.length(); i++) {
            JSONObject item = values.optJSONObject(i);
            if (item == null || item.optBoolean("isDir", false) || item.optBoolean("isVideo", false)) {
                continue;
            }
            Song parsed = Song.fromJson(item);
            if (Compat.isNotBlank(parsed.id)) {
                result.add(parsed);
            }
        }
        return result;
    }

    private List<Song> searchByMethod(String method, String responseKey, String query) throws Exception {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("query", query);
        params.put("artistCount", "0");
        params.put("albumCount", "0");
        params.put("songCount", "100");
        JSONObject response = request(method, params);
        return songs(response.optJSONObject(responseKey), "song");
    }

    private List<Song> localSearch(String query) throws Exception {
        String clean = query.toLowerCase(Locale.ROOT);
        List<Song> result = new ArrayList<>();
        for (Song song : allSongs()) {
            if (matchesSong(song, clean)) result.add(song);
            if (result.size() >= 100) break;
        }
        return result;
    }

    private boolean matchesSong(Song song, String query) {
        return song.title.toLowerCase(Locale.ROOT).contains(query)
                || song.artist.toLowerCase(Locale.ROOT).contains(query)
                || song.album.toLowerCase(Locale.ROOT).contains(query)
                || song.genre.toLowerCase(Locale.ROOT).contains(query);
    }

    private void addSongs(List<Song> target, LinkedHashSet<String> seen, List<Song> songs) {
        for (Song song : songs) {
            if (Compat.isNotBlank(song.id) && seen.add(song.id)) target.add(song);
        }
    }

    private List<LibraryItem> albumItems(JSONArray values) {
        List<LibraryItem> result = new ArrayList<>();
        if (values == null) return result;
        for (int i = 0; i < values.length(); i++) {
            JSONObject value = values.optJSONObject(i);
            if (value == null) continue;
            String id = jsonText(value, "id", "");
            if (Compat.isBlank(id)) continue;
            String name = firstNonBlank(
                    jsonText(value, "name", ""),
                    jsonText(value, "album", ""),
                    jsonText(value, "title", ""),
                    "未命名专辑"
            );
            String artist = jsonText(value, "artist", "未知音乐人");
            int year = value.optInt("year");
            int count = value.optInt("songCount");
            String subtitle = artist + (year > 0 ? " · " + year : "") + " · " + count + " 首";
            result.add(new LibraryItem(
                    LibraryItem.Type.ALBUM,
                    id,
                    name,
                    subtitle,
                    jsonText(value, "coverArt", "")
            ));
        }
        return result;
    }

    private JSONArray asArray(JSONObject parent, String key) {
        if (parent == null) return new JSONArray();
        JSONArray values = parent.optJSONArray(key);
        if (values != null) return values;
        JSONArray result = new JSONArray();
        Object value = parent.opt(key);
        if (value != null && value != JSONObject.NULL) result.put(value);
        return result;
    }

    private static String jsonText(JSONObject parent, String key, String fallback) {
        if (parent == null) return fallback;
        Object raw = parent.opt(key);
        if (raw instanceof String s) return s;
        if (raw instanceof Number n) return String.valueOf(n);
        return fallback;
    }

    private static String firstNonBlank(String... candidates) {
        for (String candidate : candidates) {
            if (Compat.isNotBlank(candidate)) return candidate;
        }
        return "";
    }

    private ScanStatus scanStatus(JSONObject response) {
        JSONObject status = response.optJSONObject("scanStatus");
        if (status == null) return new ScanStatus(false, 0);
        return new ScanStatus(status.optBoolean("scanning"), status.optInt("count"));
    }

    private String salt() {
        byte[] bytes = new byte[12];
        random.nextBytes(bytes);
        StringBuilder result = new StringBuilder();
        for (byte value : bytes) result.append(String.format(Locale.US, "%02x", value));
        return result.toString();
    }

    private static String md5(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("MD5").digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder result = new StringBuilder();
            for (byte b : digest) result.append(String.format(Locale.US, "%02x", b));
            return result.toString();
        } catch (Exception error) {
            throw new IllegalStateException(error);
        }
    }
}
