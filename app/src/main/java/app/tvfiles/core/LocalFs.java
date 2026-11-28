package app.tvfiles.core;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;

public final class LocalFs implements Fs {
    public static final String ID = "local";

    @Override public String id() { return ID; }

    @Override public List<Entry> list(String path) throws IOException {
        File[] children = new File(path).listFiles();
        if (children == null) throw new IOException("Can't read this folder: " + path);
        List<Entry> out = new ArrayList<>(children.length);
        for (File child : children) {
            Entry e = entry(child);
            if (e != null) out.add(e);
        }
        return out;
    }

    private static Entry entry(File f) throws IOException {
        BasicFileAttributes a;
        try {
            a = Files.readAttributes(f.toPath(), BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (NoSuchFileException e) {
            return null;
        }
        if (a.isSymbolicLink()) {
            return new Entry(f.getName(), f.isDirectory(), f.length(), f.lastModified(), true);
        }
        return new Entry(f.getName(), a.isDirectory(), a.isDirectory() ? 0 : a.size(),
                a.lastModifiedTime().toMillis());
    }

    @Override public Entry stat(String path) throws IOException {
        return entry(new File(path));
    }

    @Override public InputStream openRead(String path) throws IOException {
        return new FileInputStream(path);
    }

    @Override public OutputStream openWrite(String path) throws IOException {
        final FileOutputStream file = new FileOutputStream(path);
        return new FilterOutputStream(file) {
            private boolean closed;
            @Override public void write(byte[] b, int off, int len) throws IOException {
                file.write(b, off, len);
            }
            @Override public void close() throws IOException {
                if (closed) return;
                closed = true;
                try {
                    file.flush();
                    file.getFD().sync();
                } finally {
                    file.close();
                }
            }
        };
    }

    @Override public RandomSource openRandom(String path) throws FileNotFoundException {
        final RandomAccessFile raf = new RandomAccessFile(path, "r");
        return new RandomSource() {
            @Override public long length() throws IOException { return raf.length(); }
            @Override public synchronized int read(long pos, byte[] b, int off, int len) throws IOException {
                raf.seek(pos);
                return raf.read(b, off, len);
            }
            @Override public void close() throws IOException { raf.close(); }
        };
    }

    @Override public void mkdir(String path) throws IOException {
        File f = new File(path);
        if (!f.mkdir() && !f.isDirectory()) throw new IOException("Can't create folder: " + path);
    }

    @Override public void delete(String path) throws IOException {
        Files.delete(new File(path).toPath());
    }

    @Override public void rename(String from, String to) throws IOException {
        File source = new File(from);
        File target = new File(to);
        if (target.exists() && !from.equalsIgnoreCase(to)) {
            throw new IOException("Already exists: " + target.getName());
        }
        if (!source.renameTo(target)) throw new IOException("Can't rename " + source.getName());
    }

    @Override public void setModified(String path, long time) {
        if (time > 0) new File(path).setLastModified(time);
    }

    @Override public String identity(String path) {
        try {
            return "file:" + new File(path).getCanonicalPath();
        } catch (IOException e) {
            return "file:" + path;
        }
    }

    @Override public long freeSpace(String path) {
        long free = new File(path).getUsableSpace();
        return free > 0 ? free : -1;
    }
}
