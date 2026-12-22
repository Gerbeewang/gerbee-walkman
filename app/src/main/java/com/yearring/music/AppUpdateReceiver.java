package com.yearring.music;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.os.Parcelable;
import android.widget.Toast;

import java.io.File;

/**
 * Receives {@link PackageInstaller} session commit callbacks and post-update
 * {@link Intent#ACTION_MY_PACKAGE_REPLACED} cleanup events.
 *
 * <p>This receiver is <b>not exported</b> so third-party apps cannot forge install status intents.
 */
public final class AppUpdateReceiver extends BroadcastReceiver {
    static final String ACTION_INSTALL_STATUS = "com.yearring.music.ACTION_UPDATE_INSTALL_STATUS";
    static final String EXTRA_APK_PATH = "apk_path";
    private static final String UPDATE_CHANNEL_ID = "app_update";
    private static final int UPDATE_NOTIFICATION_ID = 2002;

    @Override
    public void onReceive(Context context, Intent intent) {
        if (context == null || intent == null) return;
        String action = intent.getAction();
        if (Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) {
            boolean wasUpdating = AppUpdater.consumeUpdateInProgress(context);
            AppUpdater.cleanUpdateCache(context);
            if (wasUpdating) {
                notifyUpdateCompleted(context);
            }
            return;
        }
        if (!ACTION_INSTALL_STATUS.equals(action)) return;

        int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        String apkPath = intent.getStringExtra(EXTRA_APK_PATH);
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Parcelable extra = intent.getParcelableExtra(Intent.EXTRA_INTENT);
            if (extra instanceof Intent confirmIntent) {
                try {
                    confirmIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    context.startActivity(confirmIntent);
                    return;
                } catch (RuntimeException ignored) {
                    // Fall through to the direct viewer fallback if launching the confirm sheet fails.
                }
            }
            fallbackOrReport(context, apkPath, status);
            return;
        }

        AppUpdater.markUpdateInProgress(context, false);
        if (status == PackageInstaller.STATUS_SUCCESS) {
            AppUpdater.cleanUpdateCache(context);
            Toast.makeText(context, "更新安装完成", Toast.LENGTH_SHORT).show();
            return;
        }
        if (status == PackageInstaller.STATUS_FAILURE_ABORTED) {
            Toast.makeText(context, "已取消更新安装", Toast.LENGTH_SHORT).show();
            return;
        }
        fallbackOrReport(context, apkPath, status);
    }

    private static void fallbackOrReport(Context context, String apkPath, int status) {
        AppUpdater.markUpdateInProgress(context, false);
        if (status != PackageInstaller.STATUS_FAILURE_CONFLICT
                && status != PackageInstaller.STATUS_FAILURE_INCOMPATIBLE
                && status != PackageInstaller.STATUS_FAILURE_STORAGE
                && Compat.isNotBlank(apkPath)) {
            File apk = new File(apkPath);
            if (AppUpdater.isInsideUpdateDir(context, apk) && apk.isFile()) {
                try {
                    AppUpdater.installViaSystemViewer(context, apk);
                    return;
                } catch (RuntimeException ignored) {
                }
            }
        }
        String reason;
        if (status == PackageInstaller.STATUS_FAILURE_CONFLICT) {
            reason = "签名不一致，请先卸载旧版本后再安装";
        } else if (status == PackageInstaller.STATUS_FAILURE_STORAGE) {
            reason = "手机存储空间不足，无法完成更新";
        } else if (status == PackageInstaller.STATUS_FAILURE_INCOMPATIBLE) {
            reason = "安装包与当前系统不兼容";
        } else {
            reason = "系统拒绝了更新安装（状态码 " + status + "）";
        }
        Toast.makeText(context, reason, Toast.LENGTH_LONG).show();
    }

    private static void notifyUpdateCompleted(Context context) {
        try {
            NotificationManager manager = context.getSystemService(NotificationManager.class);
            if (manager == null) return;
            NotificationChannel channel = new NotificationChannel(
                    UPDATE_CHANNEL_ID,
                    "应用更新",
                    NotificationManager.IMPORTANCE_DEFAULT
            );
            channel.setDescription("提示应用版本更新已完成");
            manager.createNotificationChannel(channel);
            Intent openIntent = new Intent(context, MainActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            PendingIntent pending = PendingIntent.getActivity(
                    context,
                    UPDATE_NOTIFICATION_ID,
                    openIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
            );
            Notification notification = new Notification.Builder(context, UPDATE_CHANNEL_ID)
                    .setSmallIcon(R.drawable.ic_stat_note)
                    .setContentTitle("已更新到 Gerbee随身听 " + BuildConfig.VERSION_NAME)
                    .setContentText("点击打开新版本")
                    .setContentIntent(pending)
                    .setAutoCancel(true)
                    .build();
            manager.notify(UPDATE_NOTIFICATION_ID, notification);
        } catch (RuntimeException ignored) {
        }
    }
}
