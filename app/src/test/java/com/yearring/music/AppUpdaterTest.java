package com.yearring.music;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {28, 35})
public class AppUpdaterTest {
    private LoopbackHttpFixture server;

    @After
    public void tearDown() {
        if (server != null) {
            server.close();
            server = null;
        }
        AppUpdater.cleanUpdateCache(RuntimeEnvironment.getApplication());
    }

    @Test
    public void versionComparisonHandlesTwoAndThreeSegmentTags() {
        assertEquals(0, AppUpdater.compareVersions("2.0", "2.0.0"));
        assertEquals(0, AppUpdater.compareVersions("v2.0.1", "2.0.1"));
        assertTrue(AppUpdater.compareVersions("v2.0.1", "2.0") > 0);
        assertTrue(AppUpdater.compareVersions("2.1", "2.0.9") > 0);
        assertTrue(AppUpdater.compareVersions("2.0.10", "2.0.2") > 0);
        assertTrue(AppUpdater.compareVersions("1.5.2", "2.0.1") < 0);
    }

    @Test
    public void productionUrlAllowlistAcceptsOnlyHttpsGitHubHosts() {
        AppUpdater prod = new AppUpdater();
        assertTrue(prod.isAllowedUrl("https://api.github.com/repos/Gerbeewang/gerbee-walkman/releases/latest"));
        assertTrue(prod.isAllowedUrl("https://github.com/Gerbeewang/gerbee-walkman/releases/download/v2.0.1/Gerbee-Walkman-2.0.1.apk"));
        assertTrue(prod.isAllowedUrl("https://release-assets.githubusercontent.com/github-production-release-asset/123/apk"));
        assertTrue(prod.isAllowedUrl("https://objects.githubusercontent.com/github-production-release-asset/123/apk"));

        assertFalse("Must reject HTTP downgrade",
                prod.isAllowedUrl("http://github.com/Gerbeewang/gerbee-walkman/releases/download/v2.0.1/a.apk"));
        assertFalse("Must reject loopback in production",
                prod.isAllowedUrl("http://127.0.0.1:8080/a.apk"));
        assertFalse("Must reject non-GitHub domain",
                prod.isAllowedUrl("https://evil-github.com/a.apk"));
        assertTrue("Must allow official mirror repo path",
                prod.isAllowedUrl("http://www.gerbee.top:18888/mirror/Gerbeewang/gerbee-walkman/latest.json"));
        assertTrue("Must allow official mirror release APK",
                prod.isAllowedUrl("http://www.gerbee.top:18888/mirror/Gerbeewang/gerbee-walkman/releases/v3.1.1/Gerbee-Walkman-3.1.1.apk"));
        assertFalse("Must reject mirror path outside repo",
                prod.isAllowedUrl("http://www.gerbee.top:18888/mirror/other/repo/latest.json"));
        assertFalse("Must reject unexpected port on mirror host",
                prod.isAllowedUrl("http://www.gerbee.top:9999/mirror/Gerbeewang/gerbee-walkman/latest.json"));
    }

    @Test
    public void checkLatestFallsBackToMirrorWhenGitHubTimesOutOrReturnsError() throws Exception {
        byte[] apkBytes = "mirror-apk-payload-3.2.0".getBytes(StandardCharsets.UTF_8);
        String sha = sha256Hex(apkBytes);
        server = new LoopbackHttpFixture(uri -> {
            String baseUrl = server.baseUrl();
            if (uri.startsWith("/gh/")) {
                return new HttpReply(503, "Service Unavailable", "text/plain", null,
                        "upstream unavailable".getBytes(StandardCharsets.UTF_8));
            }
            if (uri.equals("/mirror/latest.json")) {
                String json = "{"
                        + "\"tag_name\":\"v3.2.0\","
                        + "\"name\":\"Gerbee随身听 3.2.0\","
                        + "\"mirror_source\":\"gerbee-mirror\","
                        + "\"body\":\"镜像更新说明\","
                        + "\"assets\":[{"
                        + "\"name\":\"Gerbee-Walkman-3.2.0.apk\","
                        + "\"size\":" + apkBytes.length + ","
                        + "\"sha256\":\"" + sha + "\","
                        + "\"browser_download_url\":\"" + baseUrl + "/mirror/releases/v3.2.0/Gerbee-Walkman-3.2.0.apk\","
                        + "\"origin_download_url\":\"" + baseUrl + "/gh/releases/download/v3.2.0/Gerbee-Walkman-3.2.0.apk\""
                        + "}]}";
                return HttpReply.okJson(json);
            }
            return new HttpReply(404, "Not Found", "text/plain", null, new byte[0]);
        });

        String baseUrl = server.baseUrl();
        AppUpdater updater = new AppUpdater(
                baseUrl + "/gh/releases/latest",
                baseUrl + "/mirror/latest.json",
                baseUrl + "/mirror",
                1500, 1500, 1500, true
        );
        AppUpdater.ReleaseInfo info = updater.checkLatest("3.1.1");
        assertTrue(info.hasUpdate);
        assertTrue(info.isFromMirror());
        assertEquals(AppUpdater.SOURCE_MIRROR, info.source);
        assertEquals("国内镜像站", info.sourceDisplayName());
        assertEquals(sha, info.sha256);

        // When check already came from mirror, candidates must only contain the mirror URL.
        assertEquals(1, updater.buildDownloadCandidates(info).size());
        assertTrue(updater.buildDownloadCandidates(info).get(0).fromMirror);
        assertTrue(updater.buildDownloadCandidates(info).get(0).url.contains("/mirror/releases/"));
    }

    @Test
    public void checkLatestFallsBackToMirrorOnGitHubTimeout() throws Exception {
        String sha = sha256Hex("timeout-mirror-apk".getBytes(StandardCharsets.UTF_8));
        server = new LoopbackHttpFixture(uri -> {
            String baseUrl = server.baseUrl();
            if (uri.startsWith("/gh/")) {
                try {
                    Thread.sleep(700L);
                } catch (InterruptedException ignored) {
                }
                return HttpReply.okJson("{}");
            }
            String json = "{"
                    + "\"tag_name\":\"v3.2.0\","
                    + "\"assets\":[{"
                    + "\"name\":\"Gerbee-Walkman-3.2.0.apk\","
                    + "\"size\":18,"
                    + "\"sha256\":\"" + sha + "\","
                    + "\"browser_download_url\":\"" + baseUrl + "/mirror/releases/v3.2.0/Gerbee-Walkman-3.2.0.apk\""
                    + "}]}";
            return HttpReply.okJson(json);
        });

        String baseUrl = server.baseUrl();
        AppUpdater updater = new AppUpdater(
                baseUrl + "/gh/releases/latest",
                baseUrl + "/mirror/latest.json",
                baseUrl + "/mirror",
                250, 250, 250, true
        );
        AppUpdater.ReleaseInfo info = updater.checkLatest("3.1.1");
        assertTrue(info.isFromMirror());
        assertEquals("3.2.0", info.version);
    }

    @Test
    public void checkLatestReportsDualSourceErrorWhenBothFail() throws Exception {
        server = new LoopbackHttpFixture(uri -> new HttpReply(
                502, "Bad Gateway", "text/plain", null, new byte[0]));
        String baseUrl = server.baseUrl();
        AppUpdater updater = new AppUpdater(
                baseUrl + "/gh/releases/latest",
                baseUrl + "/mirror/latest.json",
                baseUrl + "/mirror",
                1000, 1000, 1000, true
        );
        try {
            updater.checkLatest("3.1.1");
            fail("Expected dual-source error");
        } catch (AppUpdater.UpdateException expected) {
            assertTrue(expected.getMessage().contains("GitHub"));
            assertTrue(expected.getMessage().contains("国内镜像站"));
            assertTrue(expected.getMessage().contains("http://www.gerbee.top:18888/mirror/"));
        }
    }

    @Test
    public void downloadFallsBackFromGitHubToMirrorAndVerifiesSha256() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        byte[] apkBytes = "fallback-verified-apk-3.2.0".getBytes(StandardCharsets.UTF_8);
        String sha = sha256Hex(apkBytes);

        server = new LoopbackHttpFixture(uri -> {
            if (uri.startsWith("/gh/")) {
                return new HttpReply(502, "Bad Gateway", "text/plain", null, new byte[0]);
            }
            if (uri.startsWith("/mirror/releases/v3.2.0/Gerbee-Walkman-3.2.0.apk")) {
                return HttpReply.okBinary(apkBytes);
            }
            return new HttpReply(404, "Not Found", "text/plain", null, new byte[0]);
        });

        File expectedTarget = new File(AppUpdater.updateDir(context), "Gerbee-Walkman-3.2.0.apk");
        PackageInfo archiveInfo = new PackageInfo();
        archiveInfo.packageName = context.getPackageName();
        archiveInfo.versionName = "3.2.0";
        archiveInfo.versionCode = BuildConfig.VERSION_CODE + 1;
        if (android.os.Build.VERSION.SDK_INT >= 28) {
            archiveInfo.setLongVersionCode(BuildConfig.VERSION_CODE + 1L);
        }
        Shadows.shadowOf(context.getPackageManager())
                .setPackageArchiveInfo(expectedTarget.getAbsolutePath(), archiveInfo);

        String baseUrl = server.baseUrl();
        AppUpdater updater = new AppUpdater(
                baseUrl + "/gh/releases/latest",
                baseUrl + "/mirror/latest.json",
                baseUrl + "/mirror",
                1500, 1500, 1500, true
        );
        AppUpdater.ReleaseInfo release = new AppUpdater.ReleaseInfo(
                true, "v3.2.0", "3.2.0", "v3.2.0", "notes",
                "Gerbee-Walkman-3.2.0.apk",
                baseUrl + "/gh/releases/download/v3.2.0/Gerbee-Walkman-3.2.0.apk",
                baseUrl + "/mirror/releases/v3.2.0/Gerbee-Walkman-3.2.0.apk",
                "", "",
                apkBytes.length,
                sha,
                AppUpdater.SOURCE_GITHUB
        );
        AtomicBoolean switchedStatus = new AtomicBoolean(false);
        File verified = updater.downloadAndVerify(
                context,
                release,
                null,
                status -> {
                    if (status.contains("国内镜像站")) switchedStatus.set(true);
                },
                new AtomicBoolean(false)
        );
        assertTrue(switchedStatus.get());
        assertTrue(verified.isFile());
        assertEquals(apkBytes.length, verified.length());
    }

    @Test
    public void downloadFromMirrorRejectsMissingOrMismatchedSha256() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        byte[] apkBytes = "mirror-tampered-apk".getBytes(StandardCharsets.UTF_8);
        server = new LoopbackHttpFixture(uri -> HttpReply.okBinary(apkBytes));
        String baseUrl = server.baseUrl();

        AppUpdater updater = new AppUpdater(
                baseUrl + "/gh/releases/latest",
                baseUrl + "/mirror/latest.json",
                baseUrl + "/mirror",
                1500, 1500, 1500, true
        );

        AppUpdater.ReleaseInfo missingHash = new AppUpdater.ReleaseInfo(
                true, "v3.2.0", "3.2.0", "v3.2.0", "",
                "Gerbee-Walkman-3.2.0.apk",
                baseUrl + "/mirror/releases/v3.2.0/Gerbee-Walkman-3.2.0.apk",
                baseUrl + "/mirror/releases/v3.2.0/Gerbee-Walkman-3.2.0.apk",
                "", "",
                apkBytes.length,
                "",
                AppUpdater.SOURCE_MIRROR
        );
        try {
            updater.downloadAndVerify(context, missingHash, null, new AtomicBoolean(false));
            fail("Expected missing SHA-256 on mirror download to be rejected");
        } catch (AppUpdater.UpdateException expected) {
            assertTrue(expected.getMessage().contains("SHA-256"));
        }

        AppUpdater.ReleaseInfo badHash = new AppUpdater.ReleaseInfo(
                true, "v3.2.0", "3.2.0", "v3.2.0", "",
                "Gerbee-Walkman-3.2.0.apk",
                baseUrl + "/mirror/releases/v3.2.0/Gerbee-Walkman-3.2.0.apk",
                baseUrl + "/mirror/releases/v3.2.0/Gerbee-Walkman-3.2.0.apk",
                "", "",
                apkBytes.length,
                sha256Hex("other-content".getBytes(StandardCharsets.UTF_8)),
                AppUpdater.SOURCE_MIRROR
        );
        try {
            updater.downloadAndVerify(context, badHash, null, new AtomicBoolean(false));
            fail("Expected mismatched SHA-256 on mirror download to be rejected");
        } catch (AppUpdater.UpdateException expected) {
            assertTrue(expected.getMessage().contains("SHA-256"));
        }
        File[] remaining = AppUpdater.updateDir(context).listFiles();
        assertTrue(remaining == null || remaining.length == 0);
    }

    @Test
    public void checkLatestDetectsNewerReleaseAndParsesAssetDigest() throws Exception {
        byte[] apkBytes = "fake-signed-apk-payload-2.0.1".getBytes(StandardCharsets.UTF_8);
        String sha = sha256Hex(apkBytes);
        server = new LoopbackHttpFixture(uri -> {
            String baseUrl = server.baseUrl();
            String json = "{"
                    + "\"tag_name\":\"v2.0.1\","
                    + "\"name\":\"Gerbee随身听 2.0.1\","
                    + "\"draft\":false,"
                    + "\"prerelease\":false,"
                    + "\"body\":\"### 更新说明\\n- 新增检查更新\\n<!-- internal -->\","
                    + "\"assets\":[{"
                    + "\"name\":\"Gerbee-Walkman-2.0.1.apk\","
                    + "\"size\":" + apkBytes.length + ","
                    + "\"digest\":\"sha256:" + sha + "\","
                    + "\"browser_download_url\":\"" + baseUrl + "/download/Gerbee-Walkman-2.0.1.apk\""
                    + "}]"
                    + "}";
            return HttpReply.okJson(json);
        });

        AppUpdater updater = new AppUpdater(server.baseUrl() + "/releases/latest", true);
        AppUpdater.ReleaseInfo newer = updater.checkLatest("2.0");
        assertTrue(newer.hasUpdate);
        assertEquals("2.0.1", newer.version);
        assertEquals("v2.0.1", newer.displayVersion);
        assertEquals(sha, newer.sha256);
        assertEquals(apkBytes.length, newer.apkSize);
        assertFalse("HTML comments must be stripped from release notes", newer.notes.contains("internal"));
        assertTrue(newer.notes.contains("新增检查更新"));

        AppUpdater.ReleaseInfo same = updater.checkLatest("2.0.1");
        assertFalse(same.hasUpdate);

        AppUpdater.ReleaseInfo ahead = updater.checkLatest("2.1.0");
        assertFalse(ahead.hasUpdate);
    }

    @Test
    public void checkLatestFallsBackToChecksumSidecarAssetWhenDigestFieldAbsent() throws Exception {
        byte[] apkBytes = "apk-binary-without-digest-field".getBytes(StandardCharsets.UTF_8);
        String sha = sha256Hex(apkBytes);
        server = new LoopbackHttpFixture(uri -> {
            String baseUrl = server.baseUrl();
            if (uri.startsWith("/dl/Gerbee-Walkman-2.0.2.sha256.txt")) {
                return HttpReply.okText(sha + "  Gerbee-Walkman-2.0.2.apk\n");
            }
            String json = "{"
                    + "\"tag_name\":\"v2.0.2\","
                    + "\"body\":\"修复若干问题\","
                    + "\"assets\":["
                    + "{\"name\":\"Gerbee-Walkman-2.0.2.apk\",\"size\":" + apkBytes.length
                    + ",\"browser_download_url\":\"" + baseUrl + "/dl/Gerbee-Walkman-2.0.2.apk\"},"
                    + "{\"name\":\"Gerbee-Walkman-2.0.2.sha256.txt\",\"size\":91"
                    + ",\"browser_download_url\":\"" + baseUrl + "/dl/Gerbee-Walkman-2.0.2.sha256.txt\"}"
                    + "]}";
            return HttpReply.okJson(json);
        });

        AppUpdater updater = new AppUpdater(server.baseUrl() + "/releases/latest", true);
        AppUpdater.ReleaseInfo info = updater.checkLatest("2.0.1");
        assertTrue(info.hasUpdate);
        assertEquals(sha, info.sha256);
    }

    @Test
    public void downloadFollowsAllowedRedirectVerifiesSha256AndExposesViaProvider() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        byte[] apkBytes = "verified-apk-content-for-2.0.2".getBytes(StandardCharsets.UTF_8);
        String sha = sha256Hex(apkBytes);

        server = new LoopbackHttpFixture(uri -> {
            if (uri.startsWith("/download/")) {
                return HttpReply.redirect(server.baseUrl() + "/cdn/asset.apk");
            }
            return HttpReply.okBinary(apkBytes);
        });

        File expectedTarget = new File(AppUpdater.updateDir(context), "Gerbee-Walkman-2.0.2.apk");
        PackageInfo archiveInfo = new PackageInfo();
        archiveInfo.packageName = context.getPackageName();
        archiveInfo.versionName = "2.0.2";
        archiveInfo.versionCode = BuildConfig.VERSION_CODE + 1;
        if (android.os.Build.VERSION.SDK_INT >= 28) {
            archiveInfo.setLongVersionCode(BuildConfig.VERSION_CODE + 1L);
        }
        Shadows.shadowOf(context.getPackageManager())
                .setPackageArchiveInfo(expectedTarget.getAbsolutePath(), archiveInfo);

        String baseUrl = server.baseUrl();
        AppUpdater updater = new AppUpdater(baseUrl + "/releases/latest", true);
        AppUpdater.ReleaseInfo release = new AppUpdater.ReleaseInfo(
                true, "v2.0.2", "2.0.2", "v2.0.2", "notes",
                "Gerbee-Walkman-2.0.2.apk",
                baseUrl + "/download/Gerbee-Walkman-2.0.2.apk",
                apkBytes.length,
                sha
        );
        AtomicLong lastProgress = new AtomicLong();
        File verified = updater.downloadAndVerify(
                context,
                release,
                (downloaded, total) -> lastProgress.set(downloaded),
                new AtomicBoolean(false)
        );

        assertTrue(verified.isFile());
        assertEquals(apkBytes.length, verified.length());
        assertEquals(apkBytes.length, lastProgress.get());

        Uri contentUri = UpdateApkProvider.uriForFile(context, verified);
        try (Cursor cursor = context.getContentResolver().query(contentUri, null, null, null, null)) {
            assertNotNull(cursor);
            assertTrue(cursor.moveToFirst());
            assertEquals(verified.getName(),
                    cursor.getString(cursor.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)));
            assertEquals(apkBytes.length,
                    cursor.getLong(cursor.getColumnIndexOrThrow(OpenableColumns.SIZE)));
        }
        try (ParcelFileDescriptor pfd = context.getContentResolver().openFileDescriptor(contentUri, "r")) {
            assertNotNull(pfd);
            assertEquals(apkBytes.length, pfd.getStatSize());
        }
    }

    @Test
    public void downloadRejectsCorruptedSha256AndDeletesTempFile() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        byte[] tamperedBytes = "tampered-payload".getBytes(StandardCharsets.UTF_8);
        String expectedSha = sha256Hex("legitimate-payload".getBytes(StandardCharsets.UTF_8));

        server = new LoopbackHttpFixture(uri -> HttpReply.okBinary(tamperedBytes));
        String baseUrl = server.baseUrl();

        AppUpdater updater = new AppUpdater(baseUrl + "/releases/latest", true);
        AppUpdater.ReleaseInfo release = new AppUpdater.ReleaseInfo(
                true, "v2.0.2", "2.0.2", "v2.0.2", "",
                "Gerbee-Walkman-2.0.2.apk",
                baseUrl + "/download/bad.apk",
                tamperedBytes.length,
                expectedSha
        );
        try {
            updater.downloadAndVerify(context, release, null, new AtomicBoolean(false));
            fail("Expected SHA-256 mismatch to abort download");
        } catch (AppUpdater.UpdateException expected) {
            assertTrue(expected.getMessage().contains("SHA-256"));
        }
        File[] remaining = AppUpdater.updateDir(context).listFiles();
        assertTrue(remaining == null || remaining.length == 0);
    }

    @Test
    public void downloadRejectsRedirectToUntrustedHost() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        server = new LoopbackHttpFixture(uri -> HttpReply.redirect("https://attacker.invalid/evil.apk"));
        String baseUrl = server.baseUrl();

        AppUpdater updater = new AppUpdater(baseUrl + "/releases/latest", true);
        AppUpdater.ReleaseInfo release = new AppUpdater.ReleaseInfo(
                true, "v2.0.2", "2.0.2", "v2.0.2", "",
                "Gerbee-Walkman-2.0.2.apk",
                baseUrl + "/download/redirect.apk",
                16L,
                sha256Hex("0123456789abcdef".getBytes(StandardCharsets.UTF_8))
        );
        try {
            updater.downloadAndVerify(context, release, null, new AtomicBoolean(false));
            fail("Expected untrusted redirect host to be rejected");
        } catch (AppUpdater.UpdateException expected) {
            assertTrue(expected.getMessage().contains("拒绝访问"));
        }
    }

    @Test
    public void downloadRejectsMismatchedPackageNameAndDeletesFile() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        byte[] apkBytes = "wrong-package-apk".getBytes(StandardCharsets.UTF_8);
        String sha = sha256Hex(apkBytes);
        server = new LoopbackHttpFixture(uri -> HttpReply.okBinary(apkBytes));
        String baseUrl = server.baseUrl();

        File expectedTarget = new File(AppUpdater.updateDir(context), "Gerbee-Walkman-2.0.2.apk");
        PackageInfo wrongPkg = new PackageInfo();
        wrongPkg.packageName = "com.attacker.spoof";
        wrongPkg.versionCode = 99;
        Shadows.shadowOf(context.getPackageManager())
                .setPackageArchiveInfo(expectedTarget.getAbsolutePath(), wrongPkg);

        AppUpdater updater = new AppUpdater(baseUrl + "/releases/latest", true);
        AppUpdater.ReleaseInfo release = new AppUpdater.ReleaseInfo(
                true, "v2.0.2", "2.0.2", "v2.0.2", "",
                "Gerbee-Walkman-2.0.2.apk",
                baseUrl + "/download/spoof.apk",
                apkBytes.length,
                sha
        );
        try {
            updater.downloadAndVerify(context, release, null, new AtomicBoolean(false));
            fail("Expected package name mismatch to abort");
        } catch (AppUpdater.UpdateException expected) {
            assertTrue(expected.getMessage().contains("包名不匹配"));
        }
        assertFalse(expectedTarget.exists());
    }

    private static String sha256Hex(byte[] data) throws Exception {
        return AppUpdater.toHex(MessageDigest.getInstance("SHA-256").digest(data));
    }

    private static final class HttpReply {
        final int status;
        final String statusText;
        final String contentType;
        final String location;
        final byte[] body;

        HttpReply(int status, String statusText, String contentType, String location, byte[] body) {
            this.status = status;
            this.statusText = statusText;
            this.contentType = contentType;
            this.location = location;
            this.body = body;
        }

        static HttpReply okJson(String json) {
            return new HttpReply(200, "OK", "application/json; charset=utf-8", null,
                    json.getBytes(StandardCharsets.UTF_8));
        }

        static HttpReply okText(String text) {
            return new HttpReply(200, "OK", "text/plain; charset=utf-8", null,
                    text.getBytes(StandardCharsets.UTF_8));
        }

        static HttpReply okBinary(byte[] bytes) {
            return new HttpReply(200, "OK", "application/octet-stream", null, bytes);
        }

        static HttpReply redirect(String target) {
            return new HttpReply(302, "Found", "text/plain", target, new byte[0]);
        }
    }

    private static final class LoopbackHttpFixture implements AutoCloseable {
        private final ServerSocket socket;
        private final Thread worker;

        LoopbackHttpFixture(Function<String, HttpReply> handler) throws IOException {
            socket = new ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"));
            worker = new Thread(() -> {
                while (!socket.isClosed()) {
                    try {
                        Socket client = socket.accept();
                        Thread handlerThread = new Thread(() -> {
                            try (Socket s = client) {
                                s.setSoTimeout(5000);
                                BufferedReader reader = new BufferedReader(
                                        new InputStreamReader(s.getInputStream(), StandardCharsets.US_ASCII));
                                String requestLine = reader.readLine();
                                if (requestLine == null) return;
                                String uri = requestLine.split(" ", 3)[1];
                                String header;
                                while ((header = reader.readLine()) != null && !header.isEmpty()) {
                                }
                                HttpReply reply = handler.apply(uri);
                                StringBuilder head = new StringBuilder();
                                head.append("HTTP/1.1 ").append(reply.status).append(' ')
                                        .append(reply.statusText).append("\r\n");
                                head.append("Content-Type: ").append(reply.contentType).append("\r\n");
                                if (reply.location != null) {
                                    head.append("Location: ").append(reply.location).append("\r\n");
                                }
                                head.append("Connection: close\r\n");
                                head.append("Content-Length: ").append(reply.body.length).append("\r\n\r\n");
                                OutputStream out = s.getOutputStream();
                                out.write(head.toString().getBytes(StandardCharsets.US_ASCII));
                                if (reply.body.length > 0) {
                                    out.write(reply.body);
                                }
                                out.flush();
                            } catch (Throwable ignored) {
                            }
                        }, "updater-loopback-conn");
                        handlerThread.setDaemon(true);
                        handlerThread.start();
                    } catch (Throwable ignored) {
                    }
                }
            }, "updater-loopback-fixture");
            worker.setDaemon(true);
            worker.start();
        }

        String baseUrl() {
            return "http://127.0.0.1:" + socket.getLocalPort();
        }

        @Override
        public void close() {
            try {
                socket.close();
                worker.join(3000);
            } catch (Exception ignored) {
            }
        }
    }
}
