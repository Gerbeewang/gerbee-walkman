package com.yearring.music;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.Locale;

public final class ArtworkStore {
    private final SharedPreferences prefs;

    public ArtworkStore(Context context) {
        prefs = context.getSharedPreferences("year_ring_artwork", Context.MODE_PRIVATE);
    }

    public String get(Song song) {
        return prefs.getString(key(song), "");
    }

    public void put(Song song, String url) {
        prefs.edit().putString(key(song), url).apply();
    }

    private String key(Song song) {
        return (song.artist + "\n" + song.album).toLowerCase(Locale.ROOT);
    }
}
