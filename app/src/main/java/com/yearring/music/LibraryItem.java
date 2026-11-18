package com.yearring.music;

public final class LibraryItem {
    public enum Type {
        ARTIST,
        ALBUM,
        PLAYLIST,
        FOLDER
    }

    public final Type type;
    public final String id;
    public final String title;
    public final String subtitle;
    public final String coverArt;

    public LibraryItem(Type type, String id, String title, String subtitle, String coverArt) {
        this.type = type;
        this.id = id;
        this.title = title;
        this.subtitle = subtitle;
        this.coverArt = coverArt;
    }
}
