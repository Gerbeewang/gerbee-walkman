package com.yearring.music;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public final class LyricsDocument {
    public static final class Line {
        public final long startMs;
        public final String text;

        public Line(long startMs, String text) {
            this.startMs = Math.max(0, startMs);
            this.text = text == null ? "" : text.trim();
        }
    }

    public final List<Line> lines;
    public final boolean synced;

    public LyricsDocument(List<Line> lines, boolean synced) {
        this.lines = Collections.unmodifiableList(new ArrayList<>(lines));
        this.synced = synced;
    }

    public static LyricsDocument empty() {
        return new LyricsDocument(Compat.listOf(), false);
    }

    public boolean isEmpty() {
        return lines.isEmpty();
    }

    public int lineIndexAt(long positionMs) {
        if (!synced || lines.isEmpty()) return -1;
        int low = 0;
        int high = lines.size() - 1;
        int result = -1;
        while (low <= high) {
            int middle = (low + high) >>> 1;
            if (lines.get(middle).startMs <= positionMs) {
                result = middle;
                low = middle + 1;
            } else {
                high = middle - 1;
            }
        }
        return result;
    }
}
