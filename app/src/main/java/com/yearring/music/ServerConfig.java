package com.yearring.music;

public final class ServerConfig {
    public final String baseUrl;
    public final String username;
    public final String secret;
    public final boolean apiKey;

    public ServerConfig(String baseUrl, String username, String secret, boolean apiKey) {
        String clean = baseUrl == null ? "" : baseUrl.trim();
        while (clean.endsWith("/")) clean = clean.substring(0, clean.length() - 1);
        this.baseUrl = clean;
        this.username = username == null ? "" : username.trim();
        this.secret = secret == null ? "" : secret;
        this.apiKey = apiKey;
    }

    public boolean isComplete() {
        return !baseUrl.isBlank() && !secret.isBlank() && (apiKey || !username.isBlank());
    }
}
