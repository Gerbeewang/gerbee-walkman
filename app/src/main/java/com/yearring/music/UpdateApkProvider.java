package com.yearring.music;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;

/**
 * Narrow, read-only {@link ContentProvider} that exposes only verified update APKs stored inside
 * {@code <cacheDir>/updates/} when falling back to the system package viewer.
 */
public final class UpdateApkProvider extends ContentProvider {
    static final String MIME_APK = "application/vnd.android.package-archive";

    static Uri uriForFile(Context context, File file) {
        return new Uri.Builder()
                .scheme("content")
                .authority(context.getPackageName() + ".updateprovider")
                .appendPath("updates")
                .appendPath(file.getName())
                .build();
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Cursor query(
            Uri uri,
            String[] projection,
            String selection,
            String[] selectionArgs,
            String sortOrder
    ) {
        File file;
        try {
            file = resolveVerifiedFile(uri);
        } catch (FileNotFoundException error) {
            return null;
        }
        String[] columns = projection != null
                ? projection
                : new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};
        String[] cols = new String[columns.length];
        Object[] values = new Object[columns.length];
        int count = 0;
        for (String col : columns) {
            if (OpenableColumns.DISPLAY_NAME.equals(col)) {
                cols[count] = OpenableColumns.DISPLAY_NAME;
                values[count++] = file.getName();
            } else if (OpenableColumns.SIZE.equals(col)) {
                cols[count] = OpenableColumns.SIZE;
                values[count++] = file.length();
            }
        }
        String[] finalCols = new String[count];
        Object[] finalValues = new Object[count];
        System.arraycopy(cols, 0, finalCols, 0, count);
        System.arraycopy(values, 0, finalValues, 0, count);
        MatrixCursor cursor = new MatrixCursor(finalCols, 1);
        cursor.addRow(finalValues);
        return cursor;
    }

    @Override
    public String getType(Uri uri) {
        return MIME_APK;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (!"r".equals(mode)) {
            throw new SecurityException("UpdateApkProvider is read-only");
        }
        File file = resolveVerifiedFile(uri);
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException("Read-only provider");
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException("Read-only provider");
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException("Read-only provider");
    }

    private File resolveVerifiedFile(Uri uri) throws FileNotFoundException {
        Context context = getContext();
        if (context == null || uri == null) throw new FileNotFoundException("Missing context or URI");
        String name = uri.getLastPathSegment();
        if (Compat.isBlank(name) || !name.endsWith(".apk") || name.contains("/") || name.contains("..")) {
            throw new FileNotFoundException("Invalid update APK name");
        }
        File baseDir = AppUpdater.updateDir(context);
        File candidate = new File(baseDir, name);
        try {
            String baseCanonical = baseDir.getCanonicalPath();
            String fileCanonical = candidate.getCanonicalPath();
            if (!fileCanonical.startsWith(baseCanonical + File.separator)) {
                throw new SecurityException("Path traversal rejected");
            }
        } catch (IOException error) {
            throw new FileNotFoundException("Cannot resolve update path");
        }
        if (!candidate.isFile()) {
            throw new FileNotFoundException("Update APK not found");
        }
        return candidate;
    }
}
