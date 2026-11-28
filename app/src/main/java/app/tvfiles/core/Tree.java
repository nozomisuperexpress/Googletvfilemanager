package app.tvfiles.core;

import java.io.IOException;

/** Recursive helpers. Links to folders are never followed. */
public final class Tree {
    private Tree() {}

    public static void delete(Fs fs, String path, Progress progress) throws IOException {
        progress.check();
        Entry e = fs.stat(path);
        if (e == null) return;
        progress.setCurrent(e.name);
        if (e.dir && !e.link) {
            for (Entry child : fs.list(path)) {
                delete(fs, PathUtil.join(path, child.name), progress);
            }
        }
        fs.delete(path);
    }

    /** Adds up an item and its contents into {files, folders, bytes}. */
    public static void count(Fs fs, String path, Entry e, Progress progress, long[] totals)
            throws IOException {
        progress.check();
        if (!e.dir) {
            totals[0]++;
            totals[2] += e.size;
            return;
        }
        totals[1]++;
        if (e.link) return;
        for (Entry child : fs.list(path)) {
            count(fs, PathUtil.join(path, child.name), child, progress, totals);
        }
    }

    public static long size(Fs fs, String path, Progress progress) throws IOException {
        progress.check();
        Entry e = fs.stat(path);
        if (e == null) return 0;
        if (!e.dir) return e.size;
        if (e.link) return 0;
        long total = 0;
        for (Entry child : fs.list(path)) {
            total += child.dir
                    ? size(fs, PathUtil.join(path, child.name), progress)
                    : child.size;
        }
        return total;
    }
}
