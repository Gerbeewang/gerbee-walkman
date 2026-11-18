package com.yearring.music;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class FavoriteStore {
    private static final String PREFS = "gerbee_favorite_cache";
    private static final String KEY_SONGS = "songs";
    private static final String KEY_FOLDERS = "folders";
    private final SharedPreferences preferences;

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
        if (song.starred || snapshot().containsKey(song.id)) return true;
        for (FavoriteFolder folder : folders()) {
            for (Song folderSong : folder.songs) {
                if (song.id.equals(folderSong.id)) return true;
            }
        }
        return false;
    }

    public void put(Song song) {
        if (song == null || song.id.isBlank()) return;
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
        try {
            String raw = preferences.getString(KEY_FOLDERS, "[]");
            JSONArray values = new JSONArray(raw);
            for (int i = 0; i < values.length(); i++) {
                JSONObject item = values.optJSONObject(i);
                if (item == null) continue;
                String id = item.optString("id");
                String name = item.optString("name");
                if (id.isBlank() || name.isBlank()) continue;
                List<Song> songs = new ArrayList<>();
                JSONArray songValues = item.optJSONArray("songs");
                if (songValues != null) {
                    for (int j = 0; j < songValues.length(); j++) {
                        JSONObject songJson = songValues.optJSONObject(j);
                        if (songJson == null) continue;
                        Song song = Song.fromJson(songJson);
                        if (!song.id.isBlank()) songs.add(song.withStarred(true));
                    }
                }
                result.add(new FavoriteFolder(id, name, songs));
            }
        } catch (Exception ignored) {
        }
        return result;
    }

    public FavoriteFolder createFolder(String name) {
        String clean = name == null ? "" : name.trim();
        if (clean.isBlank()) clean = "未命名收藏夹";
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
        if (folderId == null || folderId.isBlank()) return;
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
        if (folderId == null || folderId.isBlank() || song == null || song.id.isBlank()) return;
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
        try {
            String raw = preferences.getString(KEY_SONGS, "[]");
            JSONArray values = new JSONArray(raw);
            for (int i = 0; i < values.length(); i++) {
                JSONObject item = values.optJSONObject(i);
                if (item == null) continue;
                Song song = Song.fromJson(item);
                if (!song.id.isBlank()) result.put(song.id, song.withStarred(true));
            }
        } catch (Exception ignored) {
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

    private void save(Map<String, Song> songs) {
        JSONArray values = new JSONArray();
        for (Song song : songs.values()) values.put(song.toJson());
        preferences.edit().putString(KEY_SONGS, values.toString()).apply();
    }

    private void saveFolders(List<FavoriteFolder> folders) {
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
    }
}
