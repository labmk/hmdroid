package com.arzumani.hmdroid.probe;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.os.Bundle;
import android.os.Binder;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import java.io.File;
import java.io.FileNotFoundException;

/** Test APK only: expose invented private fixture files to the real Android share surface. */
public final class FixtureFiles extends ContentProvider {
    @Override public boolean onCreate() { return true; }
    private File file(Uri uri) throws FileNotFoundException {
        String name = uri.getLastPathSegment();
        if (name == null || !name.matches("[A-Za-z0-9_-]+\\.(txt|png|jpg|pdf)") || getContext() == null) throw new FileNotFoundException();
        File f = new File(new File(getContext().getCacheDir(), "fixtures"), name);
        return f;
    }
    @Override public Cursor query(Uri uri, String[] projection, String selection, String[] args, String order) {
        try {
            File f = file(uri);
            if (!f.isFile()) return null;
            MatrixCursor c = new MatrixCursor(new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE});
            c.addRow(new Object[]{f.getName(), f.length()}); return c;
        } catch (FileNotFoundException e) { return null; }
    }
    @Override public String getType(Uri uri) { return uri.toString().endsWith(".pdf") ? "application/pdf" : uri.toString().endsWith(".png") ? "image/png" : uri.toString().endsWith(".jpg") ? "image/jpeg" : "text/plain"; }
    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (uri.getPathSegments().size() > 1 && uri.getPathSegments().get(0).equals("images")) {
            long identity = Binder.clearCallingIdentity();
            try {
                String value = getContext().getSharedPreferences("fixture-media", 0).getString(uri.getLastPathSegment(), null);
                if (value == null) throw new FileNotFoundException();
                return getContext().getContentResolver().openFileDescriptor(Uri.parse(value), mode.equals("w") ? "wt" : mode);
            } finally { Binder.restoreCallingIdentity(identity); }
        }
        File f = file(uri);
        if (mode.equals("r")) return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
        if (!mode.equals("w") && !mode.equals("wt")) throw new FileNotFoundException();
        if (!f.getParentFile().isDirectory() && !f.getParentFile().mkdirs()) throw new FileNotFoundException();
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_WRITE_ONLY | ParcelFileDescriptor.MODE_CREATE | ParcelFileDescriptor.MODE_TRUNCATE);
    }
    @Override public Bundle call(String method, String name, Bundle extras) {
        long identity = Binder.clearCallingIdentity();
        try {
            android.content.SharedPreferences prefs = getContext().getSharedPreferences("fixture-media", 0);
            if (method.equals("clearImages")) {
                for (Object value : prefs.getAll().values()) getContext().getContentResolver().delete(Uri.parse((String)value), null, null);
                prefs.edit().clear().commit(); return new Bundle();
            }
            if (name == null || !name.matches("invented-[0-9]+\\.(png|jpg)")) throw new IllegalArgumentException();
            Uri uri;
            if (method.equals("image")) {
                ContentValues values = new ContentValues();
                values.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
                values.put(MediaStore.MediaColumns.MIME_TYPE, name.endsWith(".jpg") ? "image/jpeg" : "image/png");
                values.put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/HMdroid-fixture");
                values.put(MediaStore.MediaColumns.IS_PENDING, 1);
                uri = getContext().getContentResolver().insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values);
                if (uri == null) throw new IllegalStateException("Fixture image was not created");
                prefs.edit().putString(name, uri.toString()).commit();
            } else if (method.equals("publish")) {
                uri = Uri.parse(prefs.getString(name, ""));
                ContentValues values = new ContentValues(); values.put(MediaStore.MediaColumns.IS_PENDING, 0);
                getContext().getContentResolver().update(uri, values, null, null);
            } else throw new IllegalArgumentException();
            Bundle result = new Bundle(); result.putString("uri", uri.toString()); return result;
        } finally { Binder.restoreCallingIdentity(identity); }
    }
    @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri uri, ContentValues values, String selection, String[] args) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri uri, String selection, String[] args) { throw new UnsupportedOperationException(); }
}
