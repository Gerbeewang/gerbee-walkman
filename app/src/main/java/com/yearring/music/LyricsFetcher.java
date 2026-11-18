package com.yearring.music;

import android.net.Uri;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;
import java.util.regex.Matcher;
import java.util.ArrayList;
import java.util.List;

public final class LyricsFetcher {
    private static final Pattern TIMESTAMP = Pattern.compile(
            "(?m)^(?:\\[[0-9]{1,3}:[0-9]{2}(?:[.:][0-9]{1,3})?])+\\s*"
    );
    private static final Pattern METADATA = Pattern.compile(
            "(?mi)^\\[(?:ar|al|ti|by|offset|length|re|ve):.*?]\\s*$"
    );
    private static final Pattern LRC_LINE = Pattern.compile(
            "\\[(\\d{1,3}):(\\d{2})(?:[.:](\\d{1,3}))?]"
    );

    public LyricsDocument fetch(Song song) throws Exception {
        Uri.Builder builder = Uri.parse("https://lrclib.net/api/get").buildUpon()
                .appendQueryParameter("artist_name", song.artist)
                .appendQueryParameter("track_name", song.title);
        if (!song.album.isBlank()) builder.appendQueryParameter("album_name", song.album);
        if (song.duration > 0) builder.appendQueryParameter("duration", String.valueOf(song.duration));
        HttpURLConnection connection = (HttpURLConnection) new URL(builder.build().toString()).openConnection();
        connection.setConnectTimeout(10000);
        connection.setReadTimeout(15000);
        connection.setRequestProperty("Accept", "application/json");
        connection.setRequestProperty("User-Agent", "GerbeeWalkman/1.2");
        int status = connection.getResponseCode();
        if (status < 200 || status >= 300) {
            connection.disconnect();
            return LyricsDocument.empty();
        }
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
        JSONObject result = new JSONObject(body.toString());
        String synced = result.optString("syncedLyrics");
        if (!synced.isBlank()) return parseLrc(synced);
        String plain = result.optString("plainLyrics");
        return fromPlainText(plain);
    }

    public static LyricsDocument parseLrc(String lyrics) {
        if (lyrics == null || lyrics.isBlank()) return LyricsDocument.empty();
        List<LyricsDocument.Line> lines = new ArrayList<>();
        for (String raw : lyrics.replace("\r", "").split("\n")) {
            Matcher matcher = LRC_LINE.matcher(raw);
            String text = LRC_LINE.matcher(raw).replaceAll("").trim();
            while (matcher.find()) {
                int minutes = Integer.parseInt(matcher.group(1));
                int seconds = Integer.parseInt(matcher.group(2));
                String fraction = matcher.group(3);
                int millis = 0;
                if (fraction != null) {
                    if (fraction.length() == 1) millis = Integer.parseInt(fraction) * 100;
                    else if (fraction.length() == 2) millis = Integer.parseInt(fraction) * 10;
                    else millis = Integer.parseInt(fraction.substring(0, 3));
                }
                if (!text.isBlank()) {
                    lines.add(new LyricsDocument.Line((minutes * 60L + seconds) * 1000L + millis, text));
                }
            }
        }
        lines.sort((left, right) -> Long.compare(left.startMs, right.startMs));
        return new LyricsDocument(lines, !lines.isEmpty());
    }

    public static LyricsDocument fromPlainText(String lyrics) {
        String cleaned = clean(lyrics);
        if (cleaned.isBlank()) return LyricsDocument.empty();
        List<LyricsDocument.Line> lines = new ArrayList<>();
        long position = 0;
        for (String line : cleaned.split("\n")) {
            if (!line.isBlank()) {
                lines.add(new LyricsDocument.Line(position, line));
                position += 4000;
            }
        }
        return new LyricsDocument(lines, false);
    }

    public static String clean(String lyrics) {
        if (lyrics == null || lyrics.isBlank()) return "";
        String cleaned = METADATA.matcher(lyrics.replace("\r", "")).replaceAll("");
        cleaned = TIMESTAMP.matcher(cleaned).replaceAll("");
        cleaned = cleaned.replaceAll("(?m)^[ \\t]+|[ \\t]+$", "");
        cleaned = cleaned.replaceAll("\\n{3,}", "\n\n");
        return cleaned.trim();
    }
}
