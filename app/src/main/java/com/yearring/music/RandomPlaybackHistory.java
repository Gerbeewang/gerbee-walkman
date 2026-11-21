package com.yearring.music;

import java.util.ArrayList;
import java.util.List;

/** The selected songs and a cursor; independent of the IDs used to avoid repeats. */
final class RandomPlaybackHistory {
    private final int capacity;
    private final List<Song> songs = new ArrayList<>();
    private int cursor = -1;

    RandomPlaybackHistory(int capacity) {
        if (capacity < 1) throw new IllegalArgumentException("History capacity must be positive");
        this.capacity = capacity;
    }

    void reset(Song song) {
        songs.clear();
        cursor = -1;
        record(song);
    }

    void record(Song song) {
        if (song == null || Compat.isBlank(song.id)) return;
        if (cursor >= 0 && songs.get(cursor).id.equals(song.id)) {
            // Restoring/retrying the current song must retain the forward history.
            songs.set(cursor, song);
            return;
        }
        discardForward();
        songs.add(song);
        cursor++;
        if (songs.size() > capacity) {
            songs.remove(0);
            cursor--;
        }
    }

    Song previous() {
        if (cursor <= 0) return null;
        return songs.get(--cursor);
    }

    Song next() {
        if (cursor + 1 >= songs.size()) return null;
        return songs.get(++cursor);
    }

    void discardForward() {
        while (songs.size() > cursor + 1) songs.remove(songs.size() - 1);
    }
}
