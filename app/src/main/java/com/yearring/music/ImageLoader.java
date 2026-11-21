package com.yearring.music;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.LruCache;
import android.widget.ImageView;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.MalformedURLException;
import java.net.URL;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class ImageLoader {
    /** Upper bound for a single cover download. A decompression bomb is otherwise fatal. */
    private static final int MAX_BYTES = 4 * 1024 * 1024;
    /** Upper bound for the decoded edge, so a small file cannot claim a huge bitmap. */
    private static final int MAX_EDGE = 1024;

    private final LruCache<String, Bitmap> cache = new LruCache<>(24);
    private final ExecutorService executor = Executors.newFixedThreadPool(3);
    private final String baseUrl;

    public ImageLoader(String baseUrl) {
        this.baseUrl = baseUrl == null ? "" : baseUrl;
    }

    public void load(String url, ImageView target) {
        if (url == null || Compat.isBlank(url)) return;
        target.setTag(url);
        Bitmap cached = cache.get(url);
        if (cached != null) {
            target.setImageBitmap(cached);
            return;
        }
        executor.execute(() -> {
            HttpURLConnection connection = null;
            try {
                URL parsed = new URL(url);
                if (!isAllowed(parsed)) return;
                connection = (HttpURLConnection) parsed.openConnection();
                connection.setConnectTimeout(10000);
                connection.setReadTimeout(15000);
                connection.setInstanceFollowRedirects(false);
                connection.setRequestProperty("User-Agent", "GerbeeWalkman/1.1");
                try (InputStream raw = connection.getInputStream();
                     BufferedInputStream input = new BufferedInputStream(raw)) {
                    byte[] data = readLimited(input, MAX_BYTES);
                    if (data == null) return;
                    BitmapFactory.Options bounds = new BitmapFactory.Options();
                    bounds.inJustDecodeBounds = true;
                    BitmapFactory.decodeByteArray(data, 0, data.length, bounds);
                    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return;
                    BitmapFactory.Options options = new BitmapFactory.Options();
                    options.inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight);
                    Bitmap bitmap = BitmapFactory.decodeByteArray(data, 0, data.length, options);
                    if (bitmap != null) {
                        cache.put(url, bitmap);
                        target.post(() -> {
                            if (url.equals(target.getTag())) target.setImageBitmap(bitmap);
                        });
                    }
                }
            } catch (Exception ignored) {
            } finally {
                if (connection != null) connection.disconnect();
            }
        });
    }

    /** Covers are only fetched from the configured server; a server-controlled URL is not a proxy. */
    private boolean isAllowed(URL candidate) {
        try {
            URL base = new URL(baseUrl);
            if (!"http".equalsIgnoreCase(candidate.getProtocol())
                    && !"https".equalsIgnoreCase(candidate.getProtocol())) return false;
            if (!base.getHost().equalsIgnoreCase(candidate.getHost())) return false;
            int basePort = base.getPort() == -1 ? base.getDefaultPort() : base.getPort();
            int port = candidate.getPort() == -1 ? candidate.getDefaultPort() : candidate.getPort();
            return basePort == port;
        } catch (MalformedURLException | RuntimeException ignored) {
            return false;
        }
    }

    private static int sampleSize(int width, int height) {
        int sample = 1;
        while (width / sample > MAX_EDGE || height / sample > MAX_EDGE) sample *= 2;
        return sample;
    }

    /** Reads at most {@code limit} bytes; returns null when the body exceeds the limit. */
    private static byte[] readLimited(InputStream input, int limit) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int read;
        while ((read = input.read(buffer)) != -1) {
            if (out.size() + read > limit) return null;
            out.write(buffer, 0, read);
        }
        return out.toByteArray();
    }

    public void shutdown() {
        executor.shutdownNow();
    }
}
