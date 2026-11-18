package com.yearring.music;

import android.os.Build;
import android.os.SystemClock;
import android.view.KeyEvent;

import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Date;
import java.util.Locale;

/** Small, process-local trace. Callers must only supply control names, states and numbers. */
final class MediaDiagnostics {
    private static final int MAX_RECORDS = 120;
    private static final Deque<String> records = new ArrayDeque<>();
    private static long startedAtMillis = System.currentTimeMillis();
    private static long startedAtElapsed = SystemClock.elapsedRealtime();
    private static long totalRecords;
    private static long keyEventCount;
    private static long commandCount;

    private MediaDiagnostics() {}

    /** Never pass stream URLs, server/login information, song data or exception messages. */
    static synchronized void record(String category, String detail) {
        append(category, detail);
    }

    static synchronized void recordKey(String route, KeyEvent event, String controllerPackage) {
        if (event == null) {
            append("key", "route=" + field(route) + " event=missing controller="
                    + field(controllerPackage));
            return;
        }
        keyEventCount++;
        append("key", "route=" + field(route)
                + " keyCode=" + event.getKeyCode()
                + " keyName=" + KeyEvent.keyCodeToString(event.getKeyCode())
                + " action=" + actionName(event.getAction())
                + " repeat=" + event.getRepeatCount()
                + " source=0x" + Integer.toHexString(event.getSource())
                + " scanCode=" + event.getScanCode()
                + " controller=" + field(controllerPackage));
    }

    static synchronized void recordCommand(String command, String controllerPackage) {
        commandCount++;
        append("command", "name=" + field(command) + " controller=" + field(controllerPackage));
    }

    static synchronized String report() {
        StringBuilder result = new StringBuilder();
        result.append("Gerbee 媒体控制诊断\n")
                .append("version=").append(BuildConfig.VERSION_NAME)
                .append(" versionCode=").append(BuildConfig.VERSION_CODE).append('\n')
                .append("Android SDK=").append(Build.VERSION.SDK_INT)
                .append(" manufacturer=").append(field(Build.MANUFACTURER))
                .append(" model=").append(field(Build.MODEL)).append('\n')
                .append("startedOrClearedAt=")
                .append(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.ROOT)
                        .format(new Date(startedAtMillis)))
                .append(" elapsedMs=").append(elapsed()).append('\n')
                .append("keyEventCount=").append(keyEventCount)
                .append(" commandCount=").append(commandCount).append('\n')
                .append("retainedRecords=").append(records.size())
                .append(" totalRecords=").append(totalRecords)
                .append(" capacity=").append(MAX_RECORDS).append('\n')
                .append("计数为各入口收到的事件次数，同一次按键可经过多个入口；不代表方向盘按下次数。\n")
                .append("仅保留本次进程运行或清空后的记录；未记录不等于车机未发送。\n")
                .append("日志仅在内存中，不读取登录信息，不写入文件，不上传。\n")
                .append("--- events ---\n");
        if (records.isEmpty()) result.append("(暂无记录)\n");
        for (String entry : records) result.append(entry).append('\n');
        return result.toString();
    }

    static synchronized void clear() {
        records.clear();
        totalRecords = 0;
        keyEventCount = 0;
        commandCount = 0;
        startedAtMillis = System.currentTimeMillis();
        startedAtElapsed = SystemClock.elapsedRealtime();
    }

    private static void append(String category, String detail) {
        totalRecords++;
        if (records.size() == MAX_RECORDS) records.removeFirst();
        records.addLast("#" + totalRecords + " +" + elapsed() + "ms ["
                + clean(category, 48) + "] " + clean(detail, 640));
    }

    private static long elapsed() {
        return Math.max(0, SystemClock.elapsedRealtime() - startedAtElapsed);
    }

    private static String field(String value) {
        return clean(value, 128);
    }

    private static String actionName(int action) {
        return switch (action) {
            case KeyEvent.ACTION_DOWN -> "ACTION_DOWN";
            case KeyEvent.ACTION_UP -> "ACTION_UP";
            case KeyEvent.ACTION_MULTIPLE -> "ACTION_MULTIPLE";
            default -> Integer.toString(action);
        };
    }

    private static String clean(String value, int maxLength) {
        if (value == null || value.isEmpty()) return "unknown";
        String singleLine = value.replace('\n', ' ').replace('\r', ' ').replace('\t', ' ');
        return singleLine.length() > maxLength
                ? singleLine.substring(0, maxLength) + "…" : singleLine;
    }
}
