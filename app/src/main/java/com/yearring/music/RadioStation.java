package com.yearring.music;

public final class RadioStation {
    public final String name;
    public final String subtitle;
    public final String streamUrl;
    public final String coverUrl;

    public RadioStation(String name, String subtitle, String streamUrl, String coverUrl) {
        this.name = name == null || Compat.isBlank(name) ? "未命名电台" : name.trim();
        this.subtitle = subtitle == null ? "" : subtitle.trim();
        this.streamUrl = streamUrl == null ? "" : streamUrl.trim();
        this.coverUrl = coverUrl == null ? "" : coverUrl.trim();
    }
}
