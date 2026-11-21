package com.yearring.music;

import android.net.Uri;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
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

    private static final String API_VERSION = "1.16.1";
    private static final String CLIENT_NAME = "GerbeeWalkman";
    private static final int ALBUM_PAGE_SIZE = 500;
    private static final int ALBUM_PAGE_LIMIT = 200;
    private static final int ALBUM_TOTAL_LIMIT = 50000;
    /** Hard cap for any JSON control response; a Subsonic reply is normally a few KB. */
    private static final int MAX_RESPONSE_BYTES = 8 * 1024 * 1024;
    private final ServerConfig config;
    private final SecureRandom random = new SecureRandom();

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
        if (musicFolderId != null && !Compat.isBlank(musicFolderId)) params.put("musicFolderId", musicFolderId);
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
                int count = value.optInt("albumCount");
                result.add(new LibraryItem(
                        LibraryItem.Type.ARTIST,
                        value.optString("id"),
                        value.optString("name", "未知音乐人"),
                        count + " 张专辑",
                        value.optString("coverArt")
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
            result.add(new LibraryItem(
                    LibraryItem.Type.FOLDER,
                    value.optString("id"),
                    value.optString("name", "未命名文件夹"),
                    "音乐文件夹",
                    ""
            ));
        }
        return result;
    }

    public List<LibraryItem> artistAlbums(String artistId) throws Exception {
        JSONObject artist = request("getArtist", Compat.mapOf("id", artistId)).optJSONObject("artist");
        return albumItems(artist == null ? null : artist.optJSONArray("album"));
    }

    public List<LibraryItem> albums(int offset, int size) throws Exception {
        return albums(offset, size, null);
    }

    private List<LibraryItem> albums(int offset, int size, String musicFolderId) throws Exception {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("type", "alphabeticalByArtist");
        params.put("offset", String.valueOf(offset));
        params.put("size", String.valueOf(Math.min(size, 500)));
        if (musicFolderId != null && !Compat.isBlank(musicFolderId)) params.put("musicFolderId", musicFolderId);
        JSONObject response = request("getAlbumList2", params);
        JSONObject list = response.optJSONObject("albumList2");
        return albumItems(list == null ? null : list.optJSONArray("album"));
    }

    public List<LibraryItem> allAlbums() throws Exception {
        List<LibraryItem> result = new ArrayList<>();
        int offset = 0;
        int pages = 0;
        while (true) {
            List<LibraryItem> page = albums(offset, ALBUM_PAGE_SIZE);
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

    public List<Song> musicFolderSongs(String musicFolderId) throws Exception {
        List<Song> result = new ArrayList<>();
        LinkedHashSet<String> seen = new LinkedHashSet<>();
        try {
            int offset = 0;
            while (offset < 100000) {
                List<LibraryItem> page = albums(offset, 500, musicFolderId);
                for (LibraryItem album : page) {
                    addSongs(result, seen, albumSongs(album.id));
                }
                if (page.size() < 500) break;
                offset += page.size();
            }
        } catch (Exception ignored) {
        }
        if (!result.isEmpty()) return result;

        for (LibraryItem artist : artists(musicFolderId)) {
            for (LibraryItem album : artistAlbums(artist.id)) {
                addSongs(result, seen, albumSongs(album.id));
            }
        }
        return result;
    }

    public List<Song> allSongs() throws Exception {
        try {
            List<Song> paged = new ArrayList<>();
            LinkedHashSet<String> pagedIds = new LinkedHashSet<>();
            int offset = 0;
            while (offset < 100000) {
                Map<String, String> params = new LinkedHashMap<>();
                params.put("query", "");
                params.put("artistCount", "0");
                params.put("albumCount", "0");
                params.put("songCount", "500");
                params.put("songOffset", String.valueOf(offset));
                JSONObject response = request("search3", params);
                List<Song> page = songs(response.optJSONObject("searchResult3"), "song");
                for (Song song : page) {
                    if (pagedIds.add(song.id)) paged.add(song);
                }
                if (page.size() < 500) return paged;
                offset += page.size();
            }
            if (!paged.isEmpty()) return paged;
        } catch (Exception ignored) {
            // Older servers may reject an empty search query; fall back to album traversal.
        }
        List<Song> result = new ArrayList<>();
        LinkedHashSet<String> seen = new LinkedHashSet<>();
        for (LibraryItem album : allAlbums()) {
            for (Song song : albumSongs(album.id)) {
                if (seen.add(song.id)) result.add(song);
            }
        }
        return result;
    }

    public List<Song> albumSongs(String albumId) throws Exception {
        JSONObject album = request("getAlbum", Compat.mapOf("id", albumId)).optJSONObject("album");
        return songs(album, "song");
    }

    public List<LibraryItem> playlists() throws Exception {
        JSONObject response = request("getPlaylists", Compat.mapOf());
        JSONObject playlists = response.optJSONObject("playlists");
        List<LibraryItem> result = new ArrayList<>();
        if (playlists == null) return result;
        JSONArray values = asArray(playlists, "playlist");
        for (int i = 0; i < values.length(); i++) {
            JSONObject value = values.optJSONObject(i);
            if (value == null) continue;
            result.add(new LibraryItem(
                    LibraryItem.Type.PLAYLIST,
                    value.optString("id"),
                    value.optString("name", "未命名歌单"),
                    value.optInt("songCount") + " 首 · " + value.optString("owner", ""),
                    value.optString("coverArt")
            ));
        }
        return result;
    }

    public List<Song> playlistSongs(String playlistId) throws Exception {
        JSONObject playlist = request("getPlaylist", Compat.mapOf("id", playlistId)).optJSONObject("playlist");
        return songs(playlist, "entry");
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
        JSONArray values = parent.optJSONArray(key);
        if (values == null) {
            JSONObject single = parent.optJSONObject(key);
            if (single != null) result.add(Song.fromJson(single));
            return result;
        }
        for (int i = 0; i < values.length(); i++) {
            JSONObject item = values.optJSONObject(i);
            if (item != null) result.add(Song.fromJson(item));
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
            if (seen.add(song.id)) target.add(song);
        }
    }

    private List<LibraryItem> albumItems(JSONArray values) {
        List<LibraryItem> result = new ArrayList<>();
        if (values == null) return result;
        for (int i = 0; i < values.length(); i++) {
            JSONObject value = values.optJSONObject(i);
            if (value == null) continue;
            String name = value.optString("name", value.optString("album", "未命名专辑"));
            String artist = value.optString("artist", "未知音乐人");
            int year = value.optInt("year");
            int count = value.optInt("songCount");
            String subtitle = artist + (year > 0 ? " · " + year : "") + " · " + count + " 首";
            result.add(new LibraryItem(
                    LibraryItem.Type.ALBUM,
                    value.optString("id"),
                    name,
                    subtitle,
                    value.optString("coverArt")
            ));
        }
        return result;
    }

    private JSONArray asArray(JSONObject parent, String key) {
        JSONArray values = parent.optJSONArray(key);
        if (values != null) return values;
        JSONArray result = new JSONArray();
        Object value = parent.opt(key);
        if (value != null && value != JSONObject.NULL) result.put(value);
        return result;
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
