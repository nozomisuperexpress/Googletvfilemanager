package app.tvfiles.core;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Copies or moves files and folders. A move removes an original only after its copy has been
 * written and verified; anything skipped or failed stays where it was.
 */
public final class Transfer {
    public static final class Result {
        public int files;
        public int skipped;
        public boolean cancelled;
        public final List<String> errors = new ArrayList<>();
        /** What a move changed, so that it can be undone. */
        public final Journal journal = new Journal();
    }

    public static final class Journal {
        /** Pairs of original and new path, for each file or whole folder that moved. */
        public final List<String[]> moved = new ArrayList<>();
        public final List<String> createdFolders = new ArrayList<>();
        /** Folders emptied and removed by the move, innermost first. */
        public final List<String> removedFolders = new ArrayList<>();
        /** Set when the move overwrote files, which undo cannot bring back. */
        public boolean replaced;

        public boolean isEmpty() {
            return moved.isEmpty() && createdFolders.isEmpty() && removedFolders.isEmpty();
        }
    }

    private final Fs from;
    private final Fs to;
    private final boolean move;
    private final Conflicts conflicts;
    private final Progress progress;
    private final Result result = new Result();
    private Conflicts.Choice remembered;
    private List<String> sources;
    private final byte[] buffer = new byte[256 * 1024];

    public Transfer(Fs from, Fs to, boolean move, Conflicts conflicts, Progress progress) {
        this.from = from;
        this.to = to;
        this.move = move;
        this.conflicts = conflicts;
        this.progress = progress;
    }

    public Result run(List<String> sources, String destDir) {
        this.sources = sources;
        try {
            if (!(move && from.id().equals(to.id()))) {
                long total = 0;
                for (String s : sources) total += Tree.size(from, s, progress);
                progress.setTotal(total);
            }
            for (String source : sources) {
                try {
                    top(source, destDir);
                } catch (Progress.Cancelled e) {
                    throw e;
                } catch (IOException | RuntimeException e) {
                    result.errors.add(PathUtil.name(source) + ": " + message(e));
                }
            }
        } catch (Progress.Cancelled e) {
            result.cancelled = true;
        } catch (IOException e) {
            result.errors.add(message(e));
        }
        return result;
    }

    /** Moves or copies one item to an exact path, which must be free. */
    public Result moveTo(String source, String target) {
        this.sources = java.util.Collections.singletonList(source);
        try {
            Entry entry = from.stat(source);
            if (entry == null) throw new IOException("No longer exists");
            if (to.stat(target) != null) throw new IOException("Something else is there now");
            item(source, entry, PathUtil.parent(target), PathUtil.name(target));
        } catch (Progress.Cancelled e) {
            result.cancelled = true;
        } catch (IOException | RuntimeException e) {
            result.errors.add(PathUtil.name(target) + ": " + message(e));
        }
        return result;
    }

    private static String message(Exception e) {
        return e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
    }

    private void top(String source, String destDir) throws IOException {
        Entry entry = from.stat(source);
        if (entry == null) throw new IOException("No longer exists");
        if (entry.dir) {
            String sourceKey = from.identity(source);
            for (String p = destDir; ; p = PathUtil.parent(p)) {
                if (to.identity(p).equals(sourceKey)) {
                    throw new IOException("Can't copy a folder into itself");
                }
                if (p.equals("/")) break;
            }
        }
        boolean sameFolder = sameFolder(PathUtil.parent(source), destDir);
        if (sameFolder) {
            if (move) {
                result.skipped++;
                return;
            }
            String name = PathUtil.uniqueName(entry.name, entry.dir, n -> exists(PathUtil.join(destDir, n)));
            item(source, entry, destDir, name);
        } else {
            item(source, entry, destDir, entry.name);
        }
    }

    /** Detects the same folder even when it is reached through two different connections. */
    private boolean sameFolder(String sourceDir, String destDir) throws IOException {
        if (from.identity(sourceDir).equals(to.identity(destDir))) return true;
        if (from.id().equals(to.id())) return false;
        String probe = FileSink.tempName();
        try {
            to.openWrite(PathUtil.join(destDir, probe)).close();
        } catch (IOException e) {
            return false; // An unwritable destination fails later with a clearer error.
        }
        try {
            return from.stat(PathUtil.join(sourceDir, probe)) != null;
        } finally {
            to.delete(PathUtil.join(destDir, probe));
        }
    }

    private boolean exists(String path) {
        try {
            return to.stat(path) != null;
        } catch (IOException e) {
            throw new IllegalStateException(e.getMessage(), e);
        }
    }

    /** Returns true if the source was completely transferred. */
    private boolean item(String source, Entry entry, String destDir, String name) throws IOException {
        progress.check();
        progress.setCurrent(entry.name);
        if (entry.link && entry.dir) {
            result.errors.add(entry.name + ": folder links are not copied");
            return false;
        }
        String target = PathUtil.join(destDir, name);
        Entry existing = to.stat(target);
        boolean replace = false;
        if (existing != null && !(existing.dir && entry.dir)) {
            boolean canReplace = !existing.dir && !entry.dir;
            Conflicts.Choice choice = resolve(name, existing, entry, canReplace);
            switch (choice) {
                case CANCEL:
                    progress.cancel();
                    throw new Progress.Cancelled();
                case SKIP:
                    result.skipped++;
                    progress.add(entry.dir ? 0 : entry.size);
                    return false;
                case KEEP_BOTH:
                    name = PathUtil.uniqueName(name, entry.dir, n -> exists(PathUtil.join(destDir, n)));
                    target = PathUtil.join(destDir, name);
                    existing = null;
                    break;
                case REPLACE:
                    replace = true;
                    break;
            }
        }

        if (move && existing == null && from.id().equals(to.id())) {
            try {
                from.rename(source, target);
                result.files++;
                result.journal.moved.add(new String[] {source, target});
                return true;
            } catch (IOException ignored) {
                // Different volume: fall through to copy, verify, delete.
                if (progress.totalBytes() < 0) {
                    long total = progress.doneBytes();
                    for (String s : sources) total += Tree.size(from, s, progress);
                    progress.setTotal(total);
                }
            }
        }

        if (entry.dir) {
            to.mkdir(target);
            if (existing == null) result.journal.createdFolders.add(target);
            boolean complete = true;
            for (Entry child : from.list(source)) {
                String childPath = PathUtil.join(source, child.name);
                try {
                    complete &= item(childPath, child, target, child.name);
                } catch (Progress.Cancelled e) {
                    throw e;
                } catch (IOException | RuntimeException e) {
                    result.errors.add(child.name + ": " + message(e));
                    complete = false;
                }
            }
            if (move && complete) {
                from.delete(source);
                result.journal.removedFolders.add(source);
            }
            return complete;
        }

        copyFile(source, entry, destDir, name, replace);
        result.files++;
        if (replace) result.journal.replaced = true;
        if (move) {
            from.delete(source);
            result.journal.moved.add(new String[] {source, target});
        }
        return true;
    }

    private Conflicts.Choice resolve(String name, Entry existing, Entry incoming, boolean canReplace) {
        if (remembered != null && (canReplace || remembered != Conflicts.Choice.REPLACE)) {
            return remembered;
        }
        Conflicts.Decision d = conflicts.ask(name, existing, incoming, canReplace);
        if (d.applyToAll) remembered = d.choice;
        if (d.choice == Conflicts.Choice.REPLACE && !canReplace) return Conflicts.Choice.SKIP;
        return d.choice;
    }

    private void copyFile(String source, Entry entry, String destDir, String name, boolean replace)
            throws IOException {
        long free = to.freeSpace(destDir);
        if (free >= 0 && entry.size > free) throw new IOException("Not enough free space");
        long before = progress.doneBytes();
        FileSink sink = new FileSink(to, destDir);
        try (InputStream in = from.openRead(source)) {
            int n;
            while ((n = in.read(buffer)) != -1) {
                progress.check();
                sink.write(buffer, 0, n);
                progress.add(n);
            }
            Entry now = from.stat(source);
            if (now == null || (!entry.link && now.size != sink.written())) {
                throw new IOException("The source changed or could not be read completely");
            }
            sink.commit(name, replace, entry.modified);
        } catch (IOException | RuntimeException e) {
            progress.setDone(before + entry.size);
            throw e;
        } finally {
            sink.abort();
        }
    }
}
