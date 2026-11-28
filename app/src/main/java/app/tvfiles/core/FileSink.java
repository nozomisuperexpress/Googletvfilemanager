package app.tvfiles.core;

import java.io.IOException;
import java.io.OutputStream;
import java.util.UUID;

/**
 * Writes a file to a temporary name and only puts it in place once it has been verified,
 * so a failed or cancelled write never damages an existing file.
 */
public final class FileSink {
    private final Fs fs;
    private final String dir;
    private final String temp;
    private final OutputStream out;
    private long written;
    private boolean finished;

    public FileSink(Fs fs, String dir) throws IOException {
        this.fs = fs;
        this.dir = dir;
        this.temp = PathUtil.join(dir, tempName());
        this.out = fs.openWrite(temp);
    }

    public static String tempName() {
        return ".tvf-" + UUID.randomUUID().toString().substring(0, 13) + ".part";
    }

    public static boolean isTempName(String name) {
        return name.startsWith(".tvf-") && name.endsWith(".part");
    }

    public void write(byte[] buffer, int offset, int length) throws IOException {
        out.write(buffer, offset, length);
        written += length;
    }

    public long written() { return written; }

    /** Closes, checks the stored size, then moves the file to its final name. */
    public String commit(String name, boolean replace, long modified) throws IOException {
        try {
            out.close();
            Entry stored = fs.stat(temp);
            if (stored == null || stored.size != written) {
                throw new IOException("Verification failed for " + name);
            }
            String target = PathUtil.join(dir, name);
            Entry existing = fs.stat(target);
            if (existing == null) {
                fs.rename(temp, target);
            } else if (replace && !existing.dir) {
                String backup = PathUtil.join(dir, tempName());
                fs.rename(target, backup);
                try {
                    fs.rename(temp, target);
                } catch (IOException e) {
                    fs.rename(backup, target);
                    throw e;
                }
                fs.delete(backup);
            } else {
                throw new IOException("Already exists: " + name);
            }
            finished = true;
            fs.setModified(target, modified);
            return target;
        } finally {
            if (!finished) abort();
        }
    }

    public void abort() {
        if (finished) return;
        finished = true;
        try { out.close(); } catch (IOException ignored) { }
        try { fs.delete(temp); } catch (IOException ignored) { }
    }
}
