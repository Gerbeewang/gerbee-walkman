package com.yearring.music;

public final class ServerConfig {
    public final String baseUrl;
    public final String username;
    public final String secret;
    public final boolean apiKey;

    public ServerConfig(String baseUrl, String username, String secret, boolean apiKey) {
        String clean = baseUrl == null ? "" : baseUrl.trim();
        while (clean.endsWith("/")) clean = clean.substring(0, clean.length() - 1);
        // A "?" or "#" in the server address would swallow "/rest/<method>.view" into a query or
        // fragment, so every request silently hit "/" instead. Drop anything after the authority.
        int query = clean.indexOf('?');
        if (query >= 0) clean = clean.substring(0, query);
        int fragment = clean.indexOf('#');
        if (fragment >= 0) clean = clean.substring(0, fragment);
        while (clean.endsWith("/")) clean = clean.substring(0, clean.length() - 1);
        this.baseUrl = clean;
        this.username = username == null ? "" : username.trim();
        this.secret = secret == null ? "" : secret;
        this.apiKey = apiKey;
    }

    public boolean isComplete() {
        return !Compat.isBlank(baseUrl) && !Compat.isBlank(secret) && (apiKey || !Compat.isBlank(username));
    }
}
