package com.arzumani.hmdroid.probe;

import android.database.Cursor;
import android.database.MatrixCursor;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract.Document;
import android.provider.DocumentsContract.Root;
import android.provider.DocumentsProvider;
import java.io.File;
import java.io.FileNotFoundException;

/** Private invented documents, selected through the real platform picker. */
public final class FixtureDocuments extends DocumentsProvider {
    private static final String[] DOCUMENT_COLUMNS = {Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_FLAGS, Document.COLUMN_SIZE};
    private File file(String id) throws FileNotFoundException {
        if (!id.matches("[A-Za-z0-9_-]+\\.pdf")) throw new FileNotFoundException();
        File file = new File(new File(getContext().getCacheDir(), "fixtures"), id);
        if (!file.isFile()) throw new FileNotFoundException();
        return file;
    }
    @Override public boolean onCreate() { return true; }
    @Override public Cursor queryRoots(String[] projection) {
        MatrixCursor cursor = new MatrixCursor(new String[]{Root.COLUMN_ROOT_ID, Root.COLUMN_DOCUMENT_ID, Root.COLUMN_TITLE, Root.COLUMN_FLAGS, Root.COLUMN_MIME_TYPES});
        cursor.addRow(new Object[]{"invented", "invented", "HMdroid fixture documents", Root.FLAG_SUPPORTS_IS_CHILD, "application/pdf"});
        return cursor;
    }
    @Override public Cursor queryDocument(String id, String[] projection) throws FileNotFoundException {
        MatrixCursor cursor = new MatrixCursor(DOCUMENT_COLUMNS);
        if (id.equals("invented")) cursor.addRow(new Object[]{id,"HMdroid fixture documents",Document.MIME_TYPE_DIR,0,0});
        else { File file = file(id); cursor.addRow(new Object[]{id,id,"application/pdf",0,file.length()}); }
        return cursor;
    }
    @Override public Cursor queryChildDocuments(String parent, String[] projection, String sort) throws FileNotFoundException {
        if (!parent.equals("invented")) throw new FileNotFoundException();
        MatrixCursor cursor = new MatrixCursor(DOCUMENT_COLUMNS);
        File[] files = new File(getContext().getCacheDir(), "fixtures").listFiles();
        if (files != null) for (File file : files) if (file.isFile() && file.getName().matches("[A-Za-z0-9_-]+\\.pdf")) cursor.addRow(new Object[]{file.getName(),file.getName(),"application/pdf",0,file.length()});
        return cursor;
    }
    @Override public boolean isChildDocument(String parent, String child) { return parent.equals("invented") && child.matches("[A-Za-z0-9_-]+\\.pdf"); }
    @Override public ParcelFileDescriptor openDocument(String id, String mode, CancellationSignal signal) throws FileNotFoundException {
        if (!mode.equals("r")) throw new FileNotFoundException();
        return ParcelFileDescriptor.open(file(id), ParcelFileDescriptor.MODE_READ_ONLY);
    }
}
