package cn.qingyan.chat;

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
import java.io.RandomAccessFile;
import java.util.UUID;

/**
 * A single scratch descriptor shared with the selected camera. The app grants
 * access to just one random URI. The file has no directory entry by the time
 * the URI leaves this app, so process death cannot leave a photo behind.
 */
public final class CaptureOutput extends ContentProvider {
    private static Uri active;
    private static RandomAccessFile file;

    static synchronized Uri create(Context context) throws IOException {
        if (active != null) throw new IOException("Camera in use");
        File tmp=File.createTempFile("capture-", ".jpg",context.getCacheDir());
        try {
            RandomAccessFile scratch=new RandomAccessFile(tmp,"rw");
            if (!tmp.delete()) {
                scratch.close();
                throw new IOException("Cannot unlink scratch file");
            }
            file=scratch;
            active=new Uri.Builder().scheme("content").authority(context.getPackageName()+".capture")
                    .appendPath(UUID.randomUUID().toString()+".jpg").build();
            return active;
        } finally {
            if (tmp.exists()) tmp.delete();
        }
    }

    /** Stop accepting opens. The caller must close the transferred descriptor. */
    static synchronized RandomAccessFile take(Uri uri) {
        if (uri==null || !uri.equals(active)) return null;
        RandomAccessFile result=file;
        file=null;
        active=null;
        return result;
    }

    @Override public boolean onCreate() { return true; }

    @Override public ParcelFileDescriptor openFile(Uri uri,String mode) throws FileNotFoundException {
        synchronized (CaptureOutput.class) {
            if (uri.equals(active) && ("r".equals(mode) || "w".equals(mode) || "wt".equals(mode) ||
                    "rw".equals(mode) || "rwt".equals(mode))) {
                try {
                    if (!"rw".equals(mode) && !"r".equals(mode)) file.setLength(0);
                    file.seek(0);
                    return ParcelFileDescriptor.dup(file.getFD());
                } catch (IOException ignored) {}
            }
        }
        throw new FileNotFoundException("Capture closed");
    }

    @Override public String getType(Uri uri) { return "image/jpeg"; }

    @Override public Cursor query(Uri uri,String[] names,String where,String[] args,String sort) {
        synchronized (CaptureOutput.class) {
            if (!uri.equals(active)) return null;
            if (names==null) names=new String[]{OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE};
            MatrixCursor cursor=new MatrixCursor(names,1);
            MatrixCursor.RowBuilder row=cursor.newRow();
            for (String name:names) {
                if (OpenableColumns.DISPLAY_NAME.equals(name)) row.add("photo.jpg");
                else if (OpenableColumns.SIZE.equals(name)) {
                    try { row.add(file.length()); } catch (IOException e) { row.add(null); }
                } else row.add(null);
            }
            return cursor;
        }
    }

    @Override public Uri insert(Uri uri,ContentValues values) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri uri,String where,String[] args) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri uri,ContentValues values,String where,String[] args) {
        throw new UnsupportedOperationException();
    }
}
