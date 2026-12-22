package com.yearring.music;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Checks {@code Gerbeewang/gerbee-walkman} GitHub Releases for a newer version, downloads and
 * verifies the signed release APK (SHA-256 + package identity + non-downgrade check), and installs
 * it directly via {@link PackageInstaller.Session} with a read-only {@link UpdateApkProvider}
 * fallback.
 */
public final class AppUpdater {
    static final String DEFAULT_RELEASE_API_URL =
            "https://api.github.com/repos/Gerbeewang/gerbee-walkman/releases/latest";
    private static final String PREFS_UPDATE = "app_updater";
    private static final String KEY_UPDATE_IN_PROGRESS = "update_in_progress";
    private static final int CONNECT_TIMEOUT_MS = 12_000;
    private static final int READ_TIMEOUT_MS = 25_000;
    private static final int MAX_REDIRECTS = 5;
    private static final int MAX_JSON_BYTES = 512 * 1024;
    private static final int MAX_CHECKSUM_BYTES = 16 * 1024;
    private static final long MAX_APK_BYTES = 100L * 1024L * 1024L;
    private static final int MAX_NOTES_LENGTH = 1500;
    private static final Pattern SHA256_PATTERN = Pattern.compile("(?i)\\b([0-9a-f]{64})\\b");
    private static final Set<String> ALLOWED_GITHUB_HOSTS = Compat.setOf(
            "api.github.com",
            "github.com",
            "objects.githubusercontent.com",
            "release-assets.githubusercontent.com"
    );

    public interface ProgressListener {
        void onProgress(long downloadedBytes, long totalBytes);
    }

    public static final class UpdateException extends Exception {
        public UpdateException(String message) {
            super(message);
        }
    }

    public static final class CancelledException extends Exception {
        public CancelledException() {
            super("已取消下载");
        }
    }

    public static final class ReleaseInfo {
        public final boolean hasUpdate;
        public final String tagName;
        public final String version;
        public final String displayVersion;
        public final String notes;
        public final String apkName;
        public final String apkUrl;
        public final long apkSize;
        public final String sha256;

        ReleaseInfo(
                boolean hasUpdate,
                String tagName,
                String version,
                String displayVersion,
                String notes,
                String apkName,
                String apkUrl,
                long apkSize,
                String sha256
        ) {
            this.hasUpdate = hasUpdate;
            this.tagName = tagName;
            this.version = version;
            this.displayVersion = displayVersion;
            this.notes = notes;
            this.apkName = apkName;
            this.apkUrl = apkUrl;
            this.apkSize = apkSize;
            this.sha256 = sha256;
        }

        static ReleaseInfo upToDate(String currentVersion) {
            String clean = normalizeVersion(currentVersion);
            return new ReleaseInfo(false, "v" + clean, clean, "v" + clean, "", "", "", 0L, "");
        }
    }

    private final String releaseApiUrl;
    private final boolean allowLoopbackForTest;

    public AppUpdater() {
        this(DEFAULT_RELEASE_API_URL, false);
    }

    AppUpdater(String releaseApiUrl, boolean allowLoopbackForTest) {
        this.releaseApiUrl = releaseApiUrl;
        this.allowLoopbackForTest = allowLoopbackForTest;
    }

    public ReleaseInfo checkLatest(String currentVersion) throws Exception {
        String rawJson = fetchBoundedString(releaseApiUrl, "application/vnd.github+json", MAX_JSON_BYTES);
        JSONObject root = new JSONObject(rawJson);
        if (root.optBoolean("draft", false) || root.optBoolean("prerelease", false)) {
            return ReleaseInfo.upToDate(currentVersion);
        }
        String rawTag = sanitizeSingleLine(root.optString("tag_name", ""), 64);
        String remoteVersion = normalizeVersion(rawTag);
        if (Compat.isBlank(remoteVersion)) {
            remoteVersion = normalizeVersion(sanitizeSingleLine(root.optString("name", ""), 64));
        }
        if (Compat.isBlank(remoteVersion)) {
            throw new UpdateException("无法识别远端版本号");
        }
        if (compareVersions(remoteVersion, currentVersion) <= 0) {
            return ReleaseInfo.upToDate(currentVersion);
        }

        JSONArray assets = root.optJSONArray("assets");
        JSONObject apkAsset = selectApkAsset(assets);
        if (apkAsset == null) {
            throw new UpdateException("发现新版本 v" + remoteVersion + "，但发布页尚未附带 APK 安装包");
        }
        String apkName = sanitizeSingleLine(apkAsset.optString("name", "Gerbee-Walkman.apk"), 128);
        String apkUrl = apkAsset.optString("browser_download_url", "").trim();
        if (!isAllowedUrl(apkUrl)) {
            throw new UpdateException("安装包下载地址不在允许的 GitHub 域名内");
        }
        long apkSize = Math.max(0L, apkAsset.optLong("size", 0L));
        if (apkSize > MAX_APK_BYTES) {
            throw new UpdateException("远端安装包体积异常，已拒绝下载");
        }

        String sha256 = parseDigestField(apkAsset.optString("digest", ""));
        if (Compat.isBlank(sha256)) {
            String checksumUrl = selectChecksumAssetUrl(assets, apkName);
            if (Compat.isNotBlank(checksumUrl) && isAllowedUrl(checksumUrl)) {
                try {
                    String checksumText = fetchBoundedString(checksumUrl, "text/plain", MAX_CHECKSUM_BYTES);
                    sha256 = extractSha256(checksumText, apkName);
                } catch (Exception ignored) {
                }
            }
        }
        String body = root.optString("body", "");
        if (Compat.isBlank(sha256)) {
            sha256 = extractSha256(body, apkName);
        }
        if (Compat.isBlank(sha256)) {
            throw new UpdateException("远端安装包缺少 SHA-256 校验信息，已拒绝不安全更新");
        }

        String displayVersion = rawTag.startsWith("v") || rawTag.startsWith("V")
                ? "v" + remoteVersion
                : "v" + remoteVersion;
        return new ReleaseInfo(
                true,
                Compat.isBlank(rawTag) ? displayVersion : rawTag,
                remoteVersion,
                displayVersion,
                sanitizeNotes(body),
                apkName,
                apkUrl,
                apkSize,
                sha256
        );
    }

    public File downloadAndVerify(
            Context context,
            ReleaseInfo release,
            ProgressListener progressListener,
            AtomicBoolean cancelled
    ) throws Exception {
        if (release == null || !release.hasUpdate) {
            throw new UpdateException("没有可安装的更新");
        }
        if (Compat.isBlank(release.sha256)) {
            throw new UpdateException("缺少安装包 SHA-256 校验值");
        }
        if (!isAllowedUrl(release.apkUrl)) {
            throw new UpdateException("安装包下载地址不在允许的 GitHub 域名内");
        }
        File dir = updateDir(context);
        if (!dir.isDirectory() && !dir.mkdirs()) {
            throw new UpdateException("无法创建更新缓存目录");
        }
        cleanDirectory(dir);

        File partFile = new File(dir, "Gerbee-Walkman-update.apk.part");
        File finalFile = new File(dir, "Gerbee-Walkman-" + safeFileToken(release.version) + ".apk");
        HttpURLConnection connection = openFollowingAllowedRedirects(
                release.apkUrl, "application/octet-stream", cancelled);
        long totalBytes = release.apkSize > 0 ? release.apkSize : connection.getContentLengthLong();
        if (totalBytes > MAX_APK_BYTES) {
            connection.disconnect();
            throw new UpdateException("安装包体积超过安全上限");
        }

        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        long downloaded = 0L;
        try (InputStream input = connection.getInputStream();
             OutputStream output = new FileOutputStream(partFile)) {
            byte[] buffer = new byte[16 * 1024];
            int read;
            while ((read = input.read(buffer)) != -1) {
                if (cancelled != null && cancelled.get()) {
                    throw new CancelledException();
                }
                downloaded += read;
                if (downloaded > MAX_APK_BYTES) {
                    throw new UpdateException("安装包体积超过安全上限");
                }
                digest.update(buffer, 0, read);
                output.write(buffer, 0, read);
                if (progressListener != null) {
                    progressListener.onProgress(downloaded, totalBytes > 0 ? totalBytes : -1L);
                }
            }
            output.flush();
        } catch (Exception error) {
            partFile.delete();
            throw error;
        } finally {
            connection.disconnect();
        }

        if (cancelled != null && cancelled.get()) {
            partFile.delete();
            throw new CancelledException();
        }
        if (downloaded <= 0L || (release.apkSize > 0L && downloaded != release.apkSize)) {
            partFile.delete();
            throw new UpdateException("安装包下载不完整，请重试");
        }

        String actualSha256 = toHex(digest.digest());
        if (!release.sha256.equalsIgnoreCase(actualSha256)) {
            partFile.delete();
            throw new UpdateException("安装包 SHA-256 校验失败，已终止安装");
        }

        if (!moveFile(partFile, finalFile)) {
            partFile.delete();
            finalFile.delete();
            throw new UpdateException("无法保存已校验的安装包");
        }

        try {
            verifyPackageArchive(context, finalFile);
        } catch (Exception error) {
            finalFile.delete();
            throw error;
        }
        return finalFile;
    }

    public static boolean canInstallPackages(Context context) {
        return context.getPackageManager().canRequestPackageInstalls();
    }

    public static Intent unknownSourcesSettingsIntent(Context context) {
        return new Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:" + context.getPackageName())
        );
    }

    public static void installApk(Context context, File apkFile) throws UpdateException {
        if (apkFile == null || !apkFile.isFile() || !isInsideUpdateDir(context, apkFile)) {
            throw new UpdateException("更新安装包不存在或已被清理，请重新下载");
        }
        verifyPackageArchive(context, apkFile);
        try {
            installViaSession(context, apkFile);
        } catch (Exception sessionError) {
            markUpdateInProgress(context, false);
            try {
                installViaSystemViewer(context, apkFile);
            } catch (RuntimeException viewerError) {
                throw new UpdateException("无法启动系统安装器，请检查系统安装权限");
            }
        }
    }

    static void installViaSession(Context context, File apkFile) throws IOException {
        PackageInstaller installer = context.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams params =
                new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setAppPackageName(context.getPackageName());
        if (apkFile.length() > 0L) {
            params.setSize(apkFile.length());
        }
        if (Build.VERSION.SDK_INT >= 31) {
            params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);
        }
        int sessionId = installer.createSession(params);
        PackageInstaller.Session session = null;
        boolean committed = false;
        try {
            session = installer.openSession(sessionId);
            try (InputStream in = new FileInputStream(apkFile);
                 OutputStream out = session.openWrite("base.apk", 0L, apkFile.length())) {
                byte[] buffer = new byte[16 * 1024];
                int read;
                while ((read = in.read(buffer)) != -1) {
                    out.write(buffer, 0, read);
                }
                session.fsync(out);
            }
            Intent statusIntent = new Intent(context, AppUpdateReceiver.class)
                    .setAction(AppUpdateReceiver.ACTION_INSTALL_STATUS)
                    .setPackage(context.getPackageName())
                    .putExtra(AppUpdateReceiver.EXTRA_APK_PATH, apkFile.getAbsolutePath());
            int pendingFlags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= 31) {
                pendingFlags |= PendingIntent.FLAG_MUTABLE;
            }
            PendingIntent pending = PendingIntent.getBroadcast(
                    context, sessionId, statusIntent, pendingFlags);
            markUpdateInProgress(context, true);
            session.commit(pending.getIntentSender());
            committed = true;
        } finally {
            if (session != null) {
                if (!committed) {
                    try {
                        session.abandon();
                    } catch (RuntimeException ignored) {
                    }
                }
                session.close();
            }
        }
    }

    static void installViaSystemViewer(Context context, File apkFile) {
        Uri contentUri = UpdateApkProvider.uriForFile(context, apkFile);
        Intent install = new Intent(Intent.ACTION_VIEW)
                .setDataAndType(contentUri, UpdateApkProvider.MIME_APK)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
        context.startActivity(install);
    }

    @SuppressWarnings("deprecation")
    static void verifyPackageArchive(Context context, File apkFile) throws UpdateException {
        PackageManager pm = context.getPackageManager();
        PackageInfo archive = pm.getPackageArchiveInfo(apkFile.getAbsolutePath(), 0);
        if (archive == null || Compat.isBlank(archive.packageName)) {
            throw new UpdateException("下载的安装包无法解析");
        }
        if (!context.getPackageName().equals(archive.packageName)) {
            throw new UpdateException("安装包包名不匹配，已拒绝安装");
        }
        long currentCode = currentVersionCode(context);
        long archiveCode = versionCodeOf(archive);
        if (currentCode > 0L && archiveCode > 0L && archiveCode < currentCode) {
            throw new UpdateException("远端安装包版本低于当前已安装版本，已拒绝降级安装");
        }
    }

    @SuppressWarnings("deprecation")
    private static long currentVersionCode(Context context) {
        try {
            PackageInfo current = context.getPackageManager()
                    .getPackageInfo(context.getPackageName(), 0);
            long code = versionCodeOf(current);
            return code > 0L ? code : BuildConfig.VERSION_CODE;
        } catch (PackageManager.NameNotFoundException ignored) {
            return BuildConfig.VERSION_CODE;
        }
    }

    @SuppressWarnings("deprecation")
    private static long versionCodeOf(PackageInfo info) {
        if (info == null) return 0L;
        if (Build.VERSION.SDK_INT >= 28) {
            return info.getLongVersionCode();
        }
        return info.versionCode;
    }

    static File updateDir(Context context) {
        return new File(context.getCacheDir(), "updates");
    }

    static boolean isInsideUpdateDir(Context context, File file) {
        if (context == null || file == null) return false;
        try {
            String base = updateDir(context).getCanonicalPath();
            String target = file.getCanonicalPath();
            return target.startsWith(base + File.separator);
        } catch (IOException error) {
            return false;
        }
    }

    static void cleanUpdateCache(Context context) {
        if (context == null) return;
        cleanDirectory(updateDir(context));
    }

    static void markUpdateInProgress(Context context, boolean inProgress) {
        context.getSharedPreferences(PREFS_UPDATE, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_UPDATE_IN_PROGRESS, inProgress)
                .apply();
    }

    static boolean consumeUpdateInProgress(Context context) {
        boolean active = context.getSharedPreferences(PREFS_UPDATE, Context.MODE_PRIVATE)
                .getBoolean(KEY_UPDATE_IN_PROGRESS, false);
        if (active) {
            markUpdateInProgress(context, false);
        }
        return active;
    }

    static String normalizeVersion(String raw) {
        if (Compat.isBlank(raw)) return "";
        String value = raw.trim();
        if (value.startsWith("v") || value.startsWith("V")) {
            value = value.substring(1).trim();
        }
        // Extract leading numeric dotted version (e.g. "Gerbee随身听 2.0.1" -> "2.0.1").
        Matcher matcher = Pattern.compile("(\\d+(?:\\.\\d+)*)").matcher(value);
        if (!matcher.find()) return "";
        return matcher.group(1);
    }

    static int compareVersions(String leftRaw, String rightRaw) {
        String left = normalizeVersion(leftRaw);
        String right = normalizeVersion(rightRaw);
        if (Compat.isBlank(left) && Compat.isBlank(right)) return 0;
        if (Compat.isBlank(left)) return -1;
        if (Compat.isBlank(right)) return 1;
        String[] leftParts = left.split("\\.");
        String[] rightParts = right.split("\\.");
        int length = Math.max(leftParts.length, rightParts.length);
        for (int i = 0; i < length; i++) {
            int l = i < leftParts.length ? parsePart(leftParts[i]) : 0;
            int r = i < rightParts.length ? parsePart(rightParts[i]) : 0;
            if (l != r) return Integer.compare(l, r);
        }
        return 0;
    }

    private static int parsePart(String part) {
        try {
            return Integer.parseInt(part);
        } catch (NumberFormatException error) {
            return 0;
        }
    }

    static String parseDigestField(String digestField) {
        if (Compat.isBlank(digestField)) return "";
        String trimmed = digestField.trim();
        if (trimmed.toLowerCase(Locale.ROOT).startsWith("sha256:")) {
            String candidate = trimmed.substring("sha256:".length()).trim().toLowerCase(Locale.ROOT);
            if (candidate.matches("[0-9a-f]{64}")) {
                return candidate;
            }
        }
        return "";
    }

    static String extractSha256(String text, String apkName) {
        if (Compat.isBlank(text)) return "";
        String[] lines = text.split("\\r?\\n");
        if (Compat.isNotBlank(apkName)) {
            for (String line : lines) {
                if (line.contains(apkName)) {
                    Matcher m = SHA256_PATTERN.matcher(line);
                    if (m.find()) return m.group(1).toLowerCase(Locale.ROOT);
                }
            }
        }
        Matcher any = SHA256_PATTERN.matcher(text);
        return any.find() ? any.group(1).toLowerCase(Locale.ROOT) : "";
    }

    boolean isAllowedUrl(String rawUrl) {
        if (Compat.isBlank(rawUrl)) return false;
        try {
            URL url = new URL(rawUrl);
            String protocol = url.getProtocol();
            String host = url.getHost();
            if (Compat.isBlank(host)) return false;
            String lowerHost = host.toLowerCase(Locale.ROOT);
            if (allowLoopbackForTest && "http".equalsIgnoreCase(protocol)
                    && ("127.0.0.1".equals(lowerHost) || "localhost".equals(lowerHost))) {
                return true;
            }
            return "https".equalsIgnoreCase(protocol) && ALLOWED_GITHUB_HOSTS.contains(lowerHost);
        } catch (Exception error) {
            return false;
        }
    }

    private String fetchBoundedString(String endpoint, String accept, int maxBytes) throws Exception {
        HttpURLConnection connection = openFollowingAllowedRedirects(endpoint, accept, null);
        try (InputStream input = connection.getInputStream()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int read;
            while ((read = input.read(buffer)) != -1) {
                if (out.size() + read > maxBytes) {
                    throw new UpdateException("更新服务器返回的数据超出预期大小");
                }
                out.write(buffer, 0, read);
            }
            return out.toString("UTF-8");
        } finally {
            connection.disconnect();
        }
    }

    private HttpURLConnection openFollowingAllowedRedirects(
            String initialUrl,
            String accept,
            AtomicBoolean cancelled
    ) throws Exception {
        String currentUrl = initialUrl;
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            if (cancelled != null && cancelled.get()) {
                throw new CancelledException();
            }
            if (!isAllowedUrl(currentUrl)) {
                throw new UpdateException("拒绝访问非官方更新地址");
            }
            HttpURLConnection connection = (HttpURLConnection) new URL(currentUrl).openConnection();
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
            connection.setReadTimeout(READ_TIMEOUT_MS);
            connection.setRequestProperty("Accept", accept);
            connection.setRequestProperty("User-Agent", "GerbeeWalkman/" + BuildConfig.VERSION_NAME);
            int status;
            try {
                status = connection.getResponseCode();
            } catch (Exception error) {
                connection.disconnect();
                throw error;
            }
            if (status >= 300 && status < 400) {
                String location = connection.getHeaderField("Location");
                connection.disconnect();
                if (Compat.isBlank(location)) {
                    throw new UpdateException("更新下载地址重定向无效");
                }
                URL resolved = new URL(new URL(currentUrl), location);
                currentUrl = resolved.toString();
                continue;
            }
            if (status == 404) {
                connection.disconnect();
                throw new UpdateException("仓库尚未发布任何 Release 版本");
            }
            if (status == 403 || status == 429) {
                connection.disconnect();
                throw new UpdateException("GitHub 接口访问频率受限，请稍后再试");
            }
            if (status < 200 || status >= 300) {
                connection.disconnect();
                throw new UpdateException("检查或下载更新失败（HTTP " + status + "）");
            }
            return connection;
        }
        throw new UpdateException("更新下载地址重定向次数过多");
    }

    private static JSONObject selectApkAsset(JSONArray assets) {
        if (assets == null) return null;
        JSONObject fallback = null;
        for (int i = 0; i < assets.length(); i++) {
            JSONObject item = assets.optJSONObject(i);
            if (item == null) continue;
            String name = item.optString("name", "");
            String lower = name.toLowerCase(Locale.ROOT);
            if (!lower.endsWith(".apk")) continue;
            if (lower.startsWith("gerbee-walkman")) return item;
            if (fallback == null) fallback = item;
        }
        return fallback;
    }

    private static String selectChecksumAssetUrl(JSONArray assets, String apkName) {
        if (assets == null) return "";
        String exact = apkName.endsWith(".apk")
                ? apkName.substring(0, apkName.length() - 4) + ".sha256.txt"
                : apkName + ".sha256.txt";
        String fallbackUrl = "";
        for (int i = 0; i < assets.length(); i++) {
            JSONObject item = assets.optJSONObject(i);
            if (item == null) continue;
            String name = item.optString("name", "");
            String url = item.optString("browser_download_url", "").trim();
            if (Compat.isBlank(url)) continue;
            if (name.equalsIgnoreCase(exact)) return url;
            String lower = name.toLowerCase(Locale.ROOT);
            if (lower.endsWith(".sha256.txt") || lower.endsWith(".sha256")
                    || lower.contains("sha256sums")) {
                fallbackUrl = url;
            }
        }
        return fallbackUrl;
    }

    private static String sanitizeSingleLine(String raw, int maxLen) {
        if (Compat.isBlank(raw)) return "";
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < raw.length() && out.length() < maxLen; i++) {
            char c = raw.charAt(i);
            if (c >= 0x20 && c != 0x7f) out.append(c);
        }
        return out.toString().trim();
    }

    private static String sanitizeNotes(String raw) {
        if (Compat.isBlank(raw)) return "";
        String normalized = raw.replace("\r\n", "\n").replace('\r', '\n').trim();
        // Strip HTML comments such as release metadata markers.
        normalized = normalized.replaceAll("<!--[\\s\\S]*?-->", "").trim();
        StringBuilder clean = new StringBuilder();
        for (int i = 0; i < normalized.length() && clean.length() < MAX_NOTES_LENGTH; i++) {
            char c = normalized.charAt(i);
            if (c == '\n' || c == '\t' || (c >= 0x20 && c != 0x7f)) {
                clean.append(c);
            }
        }
        if (normalized.length() > MAX_NOTES_LENGTH) {
            clean.append("\n…");
        }
        return clean.toString().trim();
    }

    private static String safeFileToken(String version) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < version.length(); i++) {
            char c = version.charAt(i);
            if ((c >= '0' && c <= '9') || (c >= 'a' && c <= 'z')
                    || (c >= 'A' && c <= 'Z') || c == '.' || c == '-') {
                out.append(c);
            }
        }
        return out.length() == 0 ? "latest" : out.toString();
    }

    private static void cleanDirectory(File dir) {
        File[] children = dir.listFiles();
        if (children == null) return;
        for (File child : children) {
            if (child.isFile()) {
                child.delete();
            }
        }
    }

    private static boolean moveFile(File source, File target) {
        if (target.exists() && !target.delete()) {
            return false;
        }
        if (source.renameTo(target)) {
            return true;
        }
        try (InputStream in = new FileInputStream(source);
             OutputStream out = new FileOutputStream(target)) {
            byte[] buffer = new byte[16 * 1024];
            int read;
            while ((read = in.read(buffer)) != -1) {
                out.write(buffer, 0, read);
            }
            out.flush();
            source.delete();
            return true;
        } catch (IOException error) {
            return false;
        }
    }

    static String toHex(byte[] bytes) {
        char[] hexChars = "0123456789abcdef".toCharArray();
        char[] out = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            int v = bytes[i] & 0xFF;
            out[i * 2] = hexChars[v >>> 4];
            out[i * 2 + 1] = hexChars[v & 0x0F];
        }
        return new String(out);
    }

    public static String formatSize(long bytes) {
        if (bytes <= 0L) return "未知大小";
        if (bytes < 1024L * 1024L) {
            return String.format(Locale.ROOT, "%.0f KB", bytes / 1024.0);
        }
        return String.format(Locale.ROOT, "%.2f MB", bytes / (1024.0 * 1024.0));
    }
}
