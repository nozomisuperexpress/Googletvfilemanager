package app.tvfiles;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.ParcelFileDescriptor;
import android.os.ProxyFileDescriptorCallback;
import android.os.storage.StorageManager;
import android.provider.OpenableColumns;
import android.system.ErrnoException;
import android.system.OsConstants;
import android.webkit.MimeTypeMap;
import app.tvfiles.core.Entry;
import app.tvfiles.core.Fs;
import app.tvfiles.core.Loc;
import app.tvfiles.core.LocalFs;
import app.tvfiles.core.PathUtil;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.List;

/** Hands single files to other apps for opening, including files on network shares. */
public final class FilesProvider extends ContentProvider {
    private static final String AUTHORITY = "app.tvfiles.files";

    public static Uri uri(Loc loc) {
        Uri.Builder b = new Uri.Builder().scheme("content").authority(AUTHORITY).appendPath(loc.fs);
        for (String part : loc.path.split("/")) if (!part.isEmpty()) b.appendPath(part);
        return b.build();
    }

    public static String mime(String name) {
        String ext = PathUtil.extension(name);
        if (ext.equals("apk")) return "application/vnd.android.package-archive";
        String type = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
        return type == null ? "application/octet-stream" : type;
    }

    private static Loc loc(Uri uri) throws FileNotFoundException {
        List<String> parts = uri.getPathSegments();
        if (parts.size() < 2) throw new FileNotFoundException();
        StringBuilder path = new StringBuilder();
        for (int i = 1; i < parts.size(); i++) {
            String p = parts.get(i);
            if (!PathUtil.validName(p)) throw new FileNotFoundException();
            path.append('/').append(p);
        }
        return new Loc(parts.get(0), path.toString());
    }

    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (!"r".equals(mode)) throw new FileNotFoundException("Read only");
        Loc loc = loc(uri);
        if (LocalFs.ID.equals(loc.fs)) {
            return ParcelFileDescriptor.open(new File(loc.path), ParcelFileDescriptor.MODE_READ_ONLY);
        }
        Fs fs = App.get().places().fs(loc.fs);
        if (fs == null) throw new FileNotFoundException();
        HandlerThread thread = null;
        Fs.RandomSource source = null;
        try {
            source = fs.openRandom(loc.path);
            long length = source.length();
            Fs.RandomSource opened = source;
            HandlerThread reader = new HandlerThread("network-file");
            reader.start();
            thread = reader;
            return getContext().getSystemService(StorageManager.class).openProxyFileDescriptor(
                    ParcelFileDescriptor.MODE_READ_ONLY, new ProxyFileDescriptorCallback() {
                        @Override public long onGetSize() { return length; }

                        @Override public int onRead(long offset, int size, byte[] data) throws ErrnoException {
                            try {
                                int total = 0;
                                while (total < size) {
                                    int n = opened.read(offset + total, data, total, size - total);
                                    if (n <= 0) break;
                                    total += n;
                                }
                                return total;
                            } catch (IOException e) {
                                throw new ErrnoException("read", OsConstants.EIO);
                            }
                        }

                        @Override public void onRelease() {
                            try { opened.close(); } catch (IOException ignored) { }
                            reader.quitSafely();
                        }
                    }, new Handler(reader.getLooper()));
        } catch (IOException e) {
            if (source != null) {
                try { source.close(); } catch (IOException ignored) { }
            }
            if (thread != null) thread.quitSafely();
            throw new FileNotFoundException(e.getMessage());
        }
    }

    @Override public Cursor query(Uri uri, String[] projection, String selection, String[] args, String sort) {
        if (projection == null) projection = new String[] {OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};
        MatrixCursor cursor = new MatrixCursor(projection);
        try {
            Loc loc = loc(uri);
            Fs fs = App.get().places().fs(loc.fs);
            Entry e = fs == null ? null : fs.stat(loc.path);
            if (e == null) return cursor;
            Object[] row = new Object[projection.length];
            for (int i = 0; i < projection.length; i++) {
                if (OpenableColumns.DISPLAY_NAME.equals(projection[i])) row[i] = e.name;
                else if (OpenableColumns.SIZE.equals(projection[i])) row[i] = e.size;
            }
            cursor.addRow(row);
        } catch (IOException e) {
            // An empty cursor tells the caller there is nothing to read.
        }
        return cursor;
    }

    @Override public boolean onCreate() { return true; }
    @Override public String getType(Uri uri) { return mime(String.valueOf(uri.getLastPathSegment())); }
    @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri uri, String s, String[] a) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri uri, ContentValues v, String s, String[] a) {
        throw new UnsupportedOperationException();
    }
}
