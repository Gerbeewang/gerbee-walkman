package com.yearring.music;

import android.net.Uri;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Fetches lyrics from lrclib.net.
 *
 * <p>All parsing is done with plain string scanning. The previous implementation used nested
 * quantifiers such as {@code (?:\[...\])+}, which is a classic catastrophic-backtracking pattern:
 * a few KB of crafted lyrics overflowed the stack, and {@link StackOverflowError} is an
 * {@link Error}, so {@code catch (Exception)} never saw it and the process died.
 */
public final class LyricsFetcher {
    /** Bounds for the remote response; lyrics are tiny compared to this. */
    private static final int MAX_RESPONSE_BYTES = 512 * 1024;
    /** Hard cap on parsed lines, so a huge body cannot exhaust memory. */
    private static final int MAX_LINES = 2000;

    public LyricsDocument fetch(Song song) {
        if (song == null) return LyricsDocument.empty();
        try {
            Uri.Builder builder = Uri.parse("https://lrclib.net/api/get").buildUpon()
                    .appendQueryParameter("artist_name", safe(song.artist))
                    .appendQueryParameter("track_name", safe(song.title));
            if (!Compat.isBlank(song.album)) builder.appendQueryParameter("album_name", song.album);
            if (song.duration > 0) builder.appendQueryParameter("duration", String.valueOf(song.duration));
            HttpURLConnection connection = (HttpURLConnection) new URL(builder.build().toString()).openConnection();
            connection.setConnectTimeout(10000);
            connection.setReadTimeout(15000);
            connection.setInstanceFollowRedirects(false);
            connection.setRequestProperty("Accept", "application/json");
            connection.setRequestProperty("User-Agent", "GerbeeWalkman/1.2");
            try {
                int status = connection.getResponseCode();
                if (status < 200 || status >= 300) return LyricsDocument.empty();
                String body;
                try (InputStream input = connection.getInputStream()) {
                    body = readLimited(input, MAX_RESPONSE_BYTES);
                }
                if (body == null) return LyricsDocument.empty();
                JSONObject result = new JSONObject(body);
                String synced = result.optString("syncedLyrics");
                if (!Compat.isBlank(synced)) return parseLrc(synced);
                String plain = result.optString("plainLyrics");
                return fromPlainText(plain);
            } finally {
                connection.disconnect();
            }
        } catch (Throwable ignored) {
            // Includes StackOverflowError and OutOfMemoryError from hostile input: degrade to no
            // lyrics instead of taking the whole process down.
            return LyricsDocument.empty();
        }
    }

    private static String safe(String value) {
        return value == null ? "" : value;
    }

    private static String readLimited(InputStream input, int limit) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int read;
        while ((read = input.read(buffer)) != -1) {
            if (out.size() + read > limit) return null;
            out.write(buffer, 0, read);
        }
        return out.toString("UTF-8");
    }

    /**
     * Removes LRC timestamps. A timestamp is {@code [mm:ss]} or {@code [mm:ss.xx]} with up to three
     * digits for minutes and optional fraction digits; several timestamps may prefix one line.
     */
    public static LyricsDocument parseLrc(String lyrics) {
        if (lyrics == null || Compat.isBlank(lyrics)) return LyricsDocument.empty();
        List<LyricsDocument.Line> lines = new ArrayList<>();
        try {
            for (String raw : lyrics.split("\n")) {
                if (lines.size() >= MAX_LINES) break;
                String line = raw.replace("\r", "");
                int index = 0;
                long start = -1;
                // Consume a run of leading timestamps; each one yields a lyric line.
                while (true) {
                    long[] stamp = timestampAt(line, index);
                    if (stamp == null) break;
                    index = (int) stamp[1];
                    start = stamp[0];
                }
                if (start < 0) continue; // not a timed line
                String text = line.substring(index).trim();
                if (!Compat.isBlank(text)) lines.add(new LyricsDocument.Line(start, text));
            }
        } catch (Throwable ignored) {
            return LyricsDocument.empty();
        }
        lines.sort((left, right) -> Long.compare(left.startMs, right.startMs));
        return new LyricsDocument(lines, true);
    }

    /**
     * Parses one timestamp at {@code from}. Returns {startMs, endIndex} or null.
     *
     * <p>Linear scan with no backtracking: the grammar is fixed, so a malformed token simply ends
     * the match at the first unexpected character.
     */
    private static long[] timestampAt(String line, int from) {
        if (from >= line.length() || line.charAt(from) != '[') return null;
        int i = from + 1;
        int minutes = 0;
        int digits = 0;
        while (i < line.length() && Character.isDigit(line.charAt(i))) {
            minutes = minutes * 10 + (line.charAt(i) - '0');
            i++;
            digits++;
            if (digits > 3) return null;
        }
        if (digits == 0 || i >= line.length() || line.charAt(i) != ':') return null;
        i++;
        int seconds = 0;
        int secDigits = 0;
        while (i < line.length() && Character.isDigit(line.charAt(i))) {
            seconds = seconds * 10 + (line.charAt(i) - '0');
            i++;
            secDigits++;
            if (secDigits > 2) return null;
        }
        if (secDigits != 2) return null;
        long millis = 0;
        if (i < line.length() && (line.charAt(i) == '.' || line.charAt(i) == ':')) {
            int fractionStart = ++i;
            int fraction = 0;
            int fracDigits = 0;
            while (i < line.length() && Character.isDigit(line.charAt(i))) {
                if (fracDigits < 3) fraction = fraction * 10 + (line.charAt(i) - '0');
                i++;
                fracDigits++;
                if (fracDigits > 3) return null;
            }
            if (fracDigits == 0) return null;
            millis = fraction;
            for (int pad = fracDigits; pad < 3; pad++) millis *= 10;
            if (fractionStart == i) return null;
        }
        if (i >= line.length() || line.charAt(i) != ']') return null;
        i++;
        return new long[]{(minutes * 60L + seconds) * 1000L + millis, i};
    }

    public static LyricsDocument fromPlainText(String lyrics) {
        String cleaned = clean(lyrics);
        if (Compat.isBlank(cleaned)) return LyricsDocument.empty();
        List<LyricsDocument.Line> lines = new ArrayList<>();
        long position = 0;
        for (String line : cleaned.split("\n")) {
            if (lines.size() >= MAX_LINES) break;
            String text = line.trim();
            if (!Compat.isBlank(text)) {
                lines.add(new LyricsDocument.Line(position, text));
                position += 4000;
            }
        }
        return new LyricsDocument(lines, false);
    }

    /** Removes {@code [ar:...]}-style metadata tags and timestamp prefixes without regex. */
    public static String clean(String lyrics) {
        if (lyrics == null || Compat.isBlank(lyrics)) return "";
        StringBuilder out = new StringBuilder(lyrics.length());
        for (String raw : lyrics.replace("\r", "").split("\n")) {
            String line = raw.trim();
            if (isMetadata(line)) continue;
            out.append(line).append('\n');
        }
        return out.toString().trim();
    }

    private static boolean isMetadata(String line) {
        if (line.length() < 5 || line.charAt(0) != '[') return false;
        int close = line.indexOf(']');
        if (close < 0) return false;
        String header = line.substring(1, close).toLowerCase(java.util.Locale.ROOT);
        if (header.startsWith("ar:") || header.startsWith("al:") || header.startsWith("ti:")
                || header.startsWith("by:") || header.startsWith("offset:")
                || header.startsWith("length:") || header.startsWith("re:") || header.startsWith("ve:")) {
            return line.substring(close + 1).trim().isEmpty();
        }
        return false;
    }
}
