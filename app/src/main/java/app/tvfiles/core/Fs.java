package app.tvfiles.core;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.List;

/** A storage location. Paths are absolute and use "/" as the separator. */
public interface Fs {

    /** Random access reader, used for archives and network media. */
    interface RandomSource extends Closeable {
        long length() throws IOException;
        /** Reads at a position; returns -1 at end of file. */
        int read(long position, byte[] buffer, int offset, int length) throws IOException;
    }

    String id();

    List<Entry> list(String path) throws IOException;

    /** Returns null when nothing exists at the path. */
    Entry stat(String path) throws IOException;

    InputStream openRead(String path) throws IOException;

    /** Creates or truncates a file. Closing the stream must flush it to storage. */
    OutputStream openWrite(String path) throws IOException;

    RandomSource openRandom(String path) throws IOException;

    /** Creates one folder level. Succeeds if the folder already exists. */
    void mkdir(String path) throws IOException;

    /** Deletes a file, a link, or an empty folder. */
    void delete(String path) throws IOException;

    /** Renames within this storage. Must fail rather than overwrite a different file. */
    void rename(String from, String to) throws IOException;

    void setModified(String path, long time);

    /** A key that is equal for two paths that name the same item, across Fs instances. */
    String identity(String path);

    /** Free bytes, or -1 if unknown. */
    long freeSpace(String path);
}
