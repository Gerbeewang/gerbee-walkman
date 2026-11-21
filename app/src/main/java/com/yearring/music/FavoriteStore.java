package com.yearring.music;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class FavoriteStore {
    private static final String PREFS = "gerbee_favorite_cache";
    private static final String KEY_SONGS = "songs";
    private static final String KEY_SONGS_BACKUP = "songs_corrupt_backup";
    private static final String KEY_FOLDERS = "folders";
    private final SharedPreferences preferences;
    /** Set when the persisted JSON is unreadable; blocks writes so data cannot be lost. */
    private volatile boolean corrupt;
    /** Snapshot of all favourite ids, rebuilt when the stored payload changes. */
    private Set<String> favoriteIds;
    /** Raw payload the cache was built from, used to detect external changes cheaply. */
    private String cachedSongsRaw;
    private String cachedFoldersRaw;

    private void ensureCache() {
        String songsRaw = preferences.getString(KEY_SONGS, "[]");
        String foldersRaw = preferences.getString(KEY_FOLDERS, "[]");
        if (favoriteIds != null && equal(songsRaw, cachedSongsRaw) && equal(foldersRaw, cachedFoldersRaw)) {
            return;
        }
        Set<String> ids = new HashSet<>();
        for (String id : snapshot().keySet()) ids.add(id);
        for (FavoriteFolder folder : folders()) {
            for (Song song : folder.songs) ids.add(song.id);
        }
        favoriteIds = ids;
        cachedSongsRaw = songsRaw;
        cachedFoldersRaw = foldersRaw;
    }

    private static boolean equal(String left, String right) {
        return left == null ? right == null : left.equals(right);
    }

    private void invalidateCache() {
        favoriteIds = null;
        cachedSongsRaw = null;
        cachedFoldersRaw = null;
    }

    public static final class FavoriteFolder {
        public final String id;
        public final String name;
        public final List<Song> songs;

        FavoriteFolder(String id, String name, List<Song> songs) {
            this.id = id;
            this.name = name;
            this.songs = songs;
        }
    }

    public FavoriteStore(Context context) {
        preferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public boolean isFavorite(Song song) {
        if (song == null) return false;
        if (song.starred) return true;
        // The cache is rebuilt only when the stored value or a write changes; re-parsing the whole
        // JSON per row made rendering a favourite list O(n^2) on the main thread.
        ensureCache();
        return favoriteIds.contains(song.id);
    }

    public void put(Song song) {
        if (song == null || Compat.isBlank(song.id)) return;
        Map<String, Song> songs = snapshot();
        songs.put(song.id, song.withStarred(true));
        save(songs);
    }

    public void remove(Song song) {
        if (song == null) return;
        Map<String, Song> songs = snapshot();
        songs.remove(song.id);
        save(songs);
        List<FavoriteFolder> folders = folders();
        boolean changed = false;
        for (FavoriteFolder folder : folders) {
            changed |= folder.songs.removeIf(item -> item.id.equals(song.id));
        }
        if (changed) saveFolders(folders);
    }

    public List<Song> merge(List<Song> serverSongs) {
        Map<String, Song> result = new LinkedHashMap<>();
        for (Song song : snapshot().values()) result.put(song.id, song.withStarred(true));
        if (serverSongs != null) {
            for (Song song : serverSongs) result.put(song.id, song.withStarred(true));
        }
        return new ArrayList<>(result.values());
    }

    public List<Song> apply(List<Song> songs) {
        Map<String, Song> cached = allCachedSongs();
        List<Song> result = new ArrayList<>();
        if (songs == null) return result;
        for (Song song : songs) {
            result.add(cached.containsKey(song.id) ? song.withStarred(true) : song);
        }
        return result;
    }

    public List<FavoriteFolder> folders() {
        List<FavoriteFolder> result = new ArrayList<>();
        String raw = preferences.getString(KEY_FOLDERS, "[]");
        if (raw == null) raw = "[]";
        try {
            JSONArray values = new JSONArray(raw);
            for (int i = 0; i < values.length(); i++) {
                JSONObject item = values.optJSONObject(i);
                if (item == null) continue;
                String id = item.optString("id");
                String name = item.optString("name");
                if (Compat.isBlank(id) || Compat.isBlank(name)) continue;
                List<Song> songs = new ArrayList<>();
                JSONArray songValues = item.optJSONArray("songs");
                if (songValues != null) {
                    for (int j = 0; j < songValues.length(); j++) {
                        JSONObject songJson = songValues.optJSONObject(j);
                        if (songJson == null) continue;
                        Song song = Song.fromJson(songJson);
                        if (!Compat.isBlank(song.id)) songs.add(song.withStarred(true));
                    }
                }
                result.add(new FavoriteFolder(id, name, songs));
            }
        } catch (Exception error) {
            corrupt = true;
            preferences.edit().putString(KEY_FOLDERS + "_corrupt_backup", raw).apply();
        }
        return result;
    }

    public FavoriteFolder createFolder(String name) {
        String clean = name == null ? "" : name.trim();
        if (Compat.isBlank(clean)) clean = "未命名收藏夹";
        List<FavoriteFolder> folders = folders();
        FavoriteFolder folder = new FavoriteFolder(
                "folder_" + System.currentTimeMillis() + "_" + folders.size(),
                clean,
                new ArrayList<>()
        );
        folders.add(folder);
        saveFolders(folders);
        return folder;
    }

    public void deleteFolder(String folderId) {
        if (folderId == null || Compat.isBlank(folderId)) return;
        List<FavoriteFolder> folders = folders();
        if (folders.removeIf(folder -> folder.id.equals(folderId))) saveFolders(folders);
    }

    public List<Song> folderSongs(String folderId) {
        for (FavoriteFolder folder : folders()) {
            if (folder.id.equals(folderId)) return new ArrayList<>(folder.songs);
        }
        return new ArrayList<>();
    }

    public void addToFolder(String folderId, Song song) {
        if (folderId == null || Compat.isBlank(folderId) || song == null || Compat.isBlank(song.id)) return;
        List<FavoriteFolder> folders = folders();
        boolean changed = false;
        for (FavoriteFolder folder : folders) {
            if (!folder.id.equals(folderId)) continue;
            folder.songs.removeIf(item -> item.id.equals(song.id));
            folder.songs.add(song.withStarred(true));
            changed = true;
            break;
        }
        if (changed) {
            put(song);
            saveFolders(folders);
        }
    }

    public void removeFromFolder(String folderId, Song song) {
        if (folderId == null || song == null) return;
        List<FavoriteFolder> folders = folders();
        boolean changed = false;
        for (FavoriteFolder folder : folders) {
            if (folder.id.equals(folderId)) {
                changed |= folder.songs.removeIf(item -> item.id.equals(song.id));
                break;
            }
        }
        if (changed) saveFolders(folders);
    }

    private Map<String, Song> snapshot() {
        Map<String, Song> result = new LinkedHashMap<>();
        String raw = preferences.getString(KEY_SONGS, "[]");
        if (raw == null) raw = "[]";
        JSONArray values = null;
        try {
            values = new JSONArray(raw);
        } catch (Exception error) {
            // The stored JSON is damaged. Keep a copy of the original text and stop writing so the
            // cache is never silently replaced by an empty list (which would lose every favourite).
            corrupt = true;
            preferences.edit().putString(KEY_SONGS_BACKUP, raw).apply();
            return result;
        }
        for (int i = 0; i < values.length(); i++) {
            JSONObject item = values.optJSONObject(i);
            if (item == null) continue;
            Song song = Song.fromJson(item);
            if (song != null && !Compat.isBlank(song.id)) result.put(song.id, song.withStarred(true));
        }
        return result;
    }

    private Map<String, Song> allCachedSongs() {
        Map<String, Song> result = snapshot();
        for (FavoriteFolder folder : folders()) {
            for (Song song : folder.songs) result.put(song.id, song.withStarred(true));
        }
        return result;
    }

    /** True when the persisted favourite list could not be parsed and writes are blocked. */
    public boolean isCorrupt() {
        snapshot();
        return corrupt;
    }

    private void save(Map<String, Song> songs) {
        if (corrupt) return; // never overwrite a damaged cache before the user reviews the backup
        JSONArray values = new JSONArray();
        for (Song song : songs.values()) values.put(song.toJson());
        preferences.edit().putString(KEY_SONGS, values.toString()).apply();
        invalidateCache();
    }

    private void saveFolders(List<FavoriteFolder> folders) {
        if (corrupt) return;
        JSONArray values = new JSONArray();
        try {
            for (FavoriteFolder folder : folders) {
                JSONObject item = new JSONObject();
                item.put("id", folder.id);
                item.put("name", folder.name);
                JSONArray songs = new JSONArray();
                for (Song song : folder.songs) songs.put(song.withStarred(true).toJson());
                item.put("songs", songs);
                values.put(item);
            }
        } catch (Exception error) {
            throw new IllegalStateException(error);
        }
        preferences.edit().putString(KEY_FOLDERS, values.toString()).apply();
        invalidateCache();
    }
}
