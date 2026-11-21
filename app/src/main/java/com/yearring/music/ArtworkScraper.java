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
import java.util.ArrayList;
import java.util.List;

public final class ArtworkScraper {
    public static final class Metadata {
        public final int year;
        public final String genre;

        public Metadata(int year, String genre) {
            this.year = year;
            this.genre = genre;
        }
    }

    public static final class Candidate {
        public final String title;
        public final String artist;
        public final String thumbnailUrl;
        public final String imageUrl;

        public Candidate(String title, String artist, String thumbnailUrl, String imageUrl) {
            this.title = title;
            this.artist = artist;
            this.thumbnailUrl = thumbnailUrl;
            this.imageUrl = imageUrl;
        }
    }

    public List<Candidate> search(String artist, String album) throws Exception {
        String term = (artist + " " + album).trim();
        String endpoint = Uri.parse("https://itunes.apple.com/search").buildUpon()
                .appendQueryParameter("term", term)
                .appendQueryParameter("entity", "album")
                .appendQueryParameter("limit", "12")
                .build()
                .toString();
        HttpURLConnection connection = (HttpURLConnection) new URL(endpoint).openConnection();
        connection.setConnectTimeout(10000);
        connection.setReadTimeout(15000);
        connection.setRequestProperty("Accept", "application/json");
        connection.setRequestProperty("User-Agent", "GerbeeWalkman/1.1");
        InputStream stream = connection.getInputStream();
        StringBuilder body = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) body.append(line);
        } finally {
            connection.disconnect();
        }
        JSONArray results = new JSONObject(body.toString()).optJSONArray("results");
        List<Candidate> candidates = new ArrayList<>();
        if (results == null) return candidates;
        for (int i = 0; i < results.length(); i++) {
            JSONObject item = results.optJSONObject(i);
            if (item == null) continue;
            String small = item.optString("artworkUrl100");
            if (Compat.isBlank(small)) continue;
            candidates.add(new Candidate(
                    item.optString("collectionName", album),
                    item.optString("artistName", artist),
                    small,
                    small.replace("100x100bb", "1200x1200bb")
            ));
        }
        return candidates;
    }

    public Metadata lookupSong(String artist, String title) throws Exception {
        String term = (artist + " " + title).trim();
        String endpoint = Uri.parse("https://itunes.apple.com/search").buildUpon()
                .appendQueryParameter("term", term)
                .appendQueryParameter("entity", "song")
                .appendQueryParameter("limit", "5")
                .build()
                .toString();
        HttpURLConnection connection = (HttpURLConnection) new URL(endpoint).openConnection();
        connection.setConnectTimeout(10000);
        connection.setReadTimeout(15000);
        connection.setRequestProperty("Accept", "application/json");
        connection.setRequestProperty("User-Agent", "GerbeeWalkman/1.1");
        StringBuilder body = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                connection.getInputStream(),
                StandardCharsets.UTF_8
        ))) {
            String line;
            while ((line = reader.readLine()) != null) body.append(line);
        } finally {
            connection.disconnect();
        }
        JSONArray results = new JSONObject(body.toString()).optJSONArray("results");
        if (results == null || results.length() == 0) return new Metadata(0, "");
        JSONObject best = results.optJSONObject(0);
        if (best == null) return new Metadata(0, "");
        String releaseDate = best.optString("releaseDate");
        int year = 0;
        if (releaseDate.length() >= 4) {
            try {
                year = Integer.parseInt(releaseDate.substring(0, 4));
            } catch (NumberFormatException ignored) {
            }
        }
        return new Metadata(year, best.optString("primaryGenreName"));
    }
}
