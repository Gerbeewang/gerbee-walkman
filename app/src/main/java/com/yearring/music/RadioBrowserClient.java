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
import java.util.LinkedHashSet;
import java.util.List;

public final class RadioBrowserClient {
    private static final String SEARCH_ENDPOINT = "https://de1.api.radio-browser.info/json/stations/search";

    public List<RadioStation> search(String query) throws Exception {
        String clean = query == null ? "" : query.trim();
        if (Compat.isBlank(clean)) return Compat.listOf();
        String endpoint = Uri.parse(SEARCH_ENDPOINT).buildUpon()
                .appendQueryParameter("name", clean)
                .appendQueryParameter("hidebroken", "true")
                .appendQueryParameter("order", "clickcount")
                .appendQueryParameter("reverse", "true")
                .appendQueryParameter("limit", "30")
                .build()
                .toString();
        JSONArray values = new JSONArray(get(endpoint));
        List<RadioStation> result = new ArrayList<>();
        LinkedHashSet<String> seen = new LinkedHashSet<>();
        for (int i = 0; i < values.length(); i++) {
            JSONObject item = values.optJSONObject(i);
            if (item == null) continue;
            String url = item.optString("url_resolved", item.optString("url"));
            if (Compat.isBlank(url) || !seen.add(url)) continue;
            String country = item.optString("country");
            String codec = item.optString("codec");
            int bitrate = item.optInt("bitrate");
            StringBuilder subtitle = new StringBuilder();
            if (!Compat.isBlank(country)) subtitle.append(country);
            if (!Compat.isBlank(codec)) {
                if (subtitle.length() > 0) subtitle.append(" · ");
                subtitle.append(codec);
            }
            if (bitrate > 0) {
                if (subtitle.length() > 0) subtitle.append(" · ");
                subtitle.append(bitrate).append("kbps");
            }
            result.add(new RadioStation(
                    item.optString("name", clean),
                    subtitle.toString(),
                    url,
                    item.optString("favicon")
            ));
        }
        return result;
    }

    private String get(String endpoint) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) new URL(endpoint).openConnection();
        connection.setConnectTimeout(12000);
        connection.setReadTimeout(20000);
        connection.setRequestProperty("Accept", "application/json");
        connection.setRequestProperty("User-Agent", "GerbeeWalkman/1.3");
        int status = connection.getResponseCode();
        InputStream stream = status >= 400 ? connection.getErrorStream() : connection.getInputStream();
        if (stream == null) throw new IllegalStateException("电台目录没有返回内容");
        StringBuilder body = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) body.append(line);
        } finally {
            connection.disconnect();
        }
        if (status >= 400) throw new IllegalStateException("电台目录请求失败：" + status);
        return body.toString();
    }
}
