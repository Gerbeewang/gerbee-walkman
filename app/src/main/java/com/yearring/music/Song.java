package com.yearring.music;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;

public final class Song {
    public final String id;
    public final String title;
    public final String artist;
    public final String album;
    public final String coverArt;
    public final String genre;
    public final List<String> genres;
    public final int year;
    public final int duration;
    public final boolean starred;
    public final String suffix;
    public final String contentType;
    public final String created;
    public final String path;
    public final String albumArtist;

    public Song(
            String id,
            String title,
            String artist,
            String album,
            String coverArt,
            String genre,
            int year,
            int duration,
            boolean starred,
            String suffix,
            String contentType,
            String created
    ) {
        this(id, title, artist, album, coverArt, genre, year, duration, starred,
                suffix, contentType, created, Compat.listOf(), "", "");
    }

    public Song(
            String id,
            String title,
            String artist,
            String album,
            String coverArt,
            String genre,
            int year,
            int duration,
            boolean starred,
            String suffix,
            String contentType,
            String created,
            List<String> genres
    ) {
        this(id, title, artist, album, coverArt, genre, year, duration, starred,
                suffix, contentType, created, genres, "", "");
    }

    public Song(
            String id,
            String title,
            String artist,
            String album,
            String coverArt,
            String genre,
            int year,
            int duration,
            boolean starred,
            String suffix,
            String contentType,
            String created,
            List<String> genres,
            String path,
            String albumArtist
    ) {
        this.id = stringOrEmpty(id);
        this.title = stringOrEmpty(title);
        this.artist = stringOrEmpty(artist);
        this.album = stringOrEmpty(album);
        this.coverArt = stringOrEmpty(coverArt);
        LinkedHashSet<String> labels = new LinkedHashSet<>();
        addGenre(labels, genre);
        if (genres != null) {
            for (String label : genres) addGenre(labels, label);
        }
        this.genres = Collections.unmodifiableList(new ArrayList<>(labels));
        this.genre = genre != null && !Compat.isBlank(genre)
                ? genre : (this.genres.isEmpty() ? "" : this.genres.get(0));
        this.year = year;
        this.duration = duration;
        this.starred = starred;
        this.suffix = stringOrEmpty(suffix);
        this.contentType = stringOrEmpty(contentType);
        this.created = stringOrEmpty(created);
        this.path = stringOrEmpty(path);
        this.albumArtist = stringOrEmpty(albumArtist);
    }

    public static Song fromJson(JSONObject value) {
        if (value == null) throw new IllegalArgumentException("歌曲元数据不能为空");
        List<String> genres = new ArrayList<>();
        JSONArray labels = value.optJSONArray("genres");
        if (labels != null) {
            for (int i = 0; i < labels.length(); i++) {
                Object label = labels.opt(i);
                if (label instanceof JSONObject object) genres.add(jsonString(object, "name", ""));
                else if (label instanceof String text) genres.add(text);
            }
        }
        String rawPath = jsonString(value, "path", "");
        String rawTitle = jsonString(value, "title", "");
        if (Compat.isBlank(rawTitle)) {
            rawTitle = jsonString(value, "name", "");
        }
        if (Compat.isBlank(rawTitle)) {
            rawTitle = fileBaseName(rawPath);
        }
        if (Compat.isBlank(rawTitle)) {
            rawTitle = "未命名歌曲";
        }
        String rawAlbumArtist = jsonString(value, "albumArtist", "");
        if (Compat.isBlank(rawAlbumArtist)) {
            rawAlbumArtist = jsonString(value, "displayAlbumArtist", "");
        }
        if (Compat.isBlank(rawAlbumArtist)) {
            JSONArray albumArtists = value.optJSONArray("albumArtists");
            if (albumArtists != null && albumArtists.length() > 0) {
                Object firstArtist = albumArtists.opt(0);
                if (firstArtist instanceof JSONObject artistObj) {
                    rawAlbumArtist = jsonString(artistObj, "name", "");
                } else if (firstArtist instanceof String artistText) {
                    rawAlbumArtist = artistText;
                }
            }
        }
        return new Song(
                jsonId(value, "id", ""),
                rawTitle,
                jsonString(value, "artist", "未知音乐人"),
                jsonString(value, "album", "未知专辑"),
                jsonId(value, "coverArt", ""),
                jsonString(value, "genre", ""),
                value.optInt("year"),
                value.optInt("duration"),
                value.has("starred") && !value.isNull("starred")
                        && !Boolean.FALSE.equals(value.opt("starred")),
                jsonString(value, "suffix", ""),
                jsonString(value, "contentType", ""),
                jsonString(value, "created", ""),
                genres,
                rawPath,
                rawAlbumArtist
        );
    }

    public Song withStarred(boolean value) {
        return new Song(id, title, artist, album, coverArt, genre, year, duration,
                value, suffix, contentType, created, genres, path, albumArtist);
    }

    public Song withPath(String realPath) {
        return new Song(id, title, artist, album, coverArt, genre, year, duration,
                starred, suffix, contentType, created, genres, realPath, albumArtist);
    }

    public JSONObject toJson() {
        try {
            JSONObject value = new JSONObject();
            value.put("id", id);
            value.put("title", title);
            value.put("artist", artist);
            value.put("album", album);
            value.put("coverArt", coverArt);
            value.put("genre", genre);
            JSONArray labels = new JSONArray();
            for (String label : genres) labels.put(new JSONObject().put("name", label));
            value.put("genres", labels);
            value.put("year", year);
            value.put("duration", duration);
            if (starred) value.put("starred", true);
            value.put("suffix", suffix);
            value.put("contentType", contentType);
            value.put("created", created);
            if (!Compat.isBlank(path)) value.put("path", path);
            if (!Compat.isBlank(albumArtist)) value.put("albumArtist", albumArtist);
            return value;
        } catch (Exception error) {
            throw new IllegalStateException(error);
        }
    }

    public String subtitle() {
        StringBuilder text = new StringBuilder(artist);
        if (!Compat.isBlank(album)) text.append(" · ").append(album);
        if (year > 0) text.append(" · ").append(year);
        return text.toString();
    }

    private static void addGenre(LinkedHashSet<String> labels, String value) {
        if (value != null && !Compat.isBlank(value)) labels.add(value.trim());
    }

    private static String stringOrEmpty(String value) {
        return value == null ? "" : value;
    }

    private static String jsonId(JSONObject value, String key, String fallback) {
        Object field = value.opt(key);
        if (field instanceof String text) return text;
        if (field instanceof Number number) return String.valueOf(number);
        return fallback;
    }

    private static String jsonString(JSONObject value, String key, String fallback) {
        Object field = value.opt(key);
        return field instanceof String text ? text : fallback;
    }

    private static String fileBaseName(String rawPath) {
        if (Compat.isBlank(rawPath)) return "";
        String normalized = rawPath.replace('\\', '/');
        int slash = normalized.lastIndexOf('/');
        String name = slash >= 0 ? normalized.substring(slash + 1) : normalized;
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }
}
