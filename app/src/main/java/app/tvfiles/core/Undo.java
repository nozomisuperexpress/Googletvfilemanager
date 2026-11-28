package app.tvfiles.core;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/** Reverses moves, renames and trips to the trash, newest first. Never overwrites anything. */
public final class Undo {
    private static final int LIMIT = 20;

    public interface Step {
        /** What will be undone, such as "Move 3 items". */
        String title();
        /** Returns the problems, one per item that could not be put back. */
        List<String> undo(Progress progress) throws IOException;
    }

    private final Deque<Step> steps = new ArrayDeque<>();

    public synchronized void push(Step step) {
        steps.push(step);
        if (steps.size() > LIMIT) steps.removeLast();
    }

    public synchronized Step peek() { return steps.peek(); }
    public synchronized Step pop() { return steps.poll(); }

    public static Step move(String title, Fs from, Fs to, Transfer.Journal journal) {
        return new Step() {
            @Override public String title() { return title; }
            @Override public List<String> undo(Progress progress) throws IOException {
                List<String> errors = new ArrayList<>();
                // Folders that the move removed come back first, outermost first.
                for (int i = journal.removedFolders.size() - 1; i >= 0; i--) {
                    try {
                        makeFolders(from, journal.removedFolders.get(i));
                    } catch (IOException e) {
                        errors.add(e.getMessage());
                    }
                }
                long total = 0;
                if (!from.id().equals(to.id())) {
                    for (String[] m : journal.moved) total += Tree.size(to, m[1], progress);
                    progress.setTotal(total);
                }
                for (int i = journal.moved.size() - 1; i >= 0; i--) {
                    progress.check();
                    String original = journal.moved.get(i)[0], now = journal.moved.get(i)[1];
                    try {
                        makeFolders(from, PathUtil.parent(original));
                        Transfer.Result r = new Transfer(to, from, true,
                                (name, existing, incoming, canReplace) ->
                                        new Conflicts.Decision(Conflicts.Choice.SKIP, false), progress)
                                .moveTo(now, original);
                        errors.addAll(r.errors);
                        if (r.cancelled) throw new Progress.Cancelled();
                    } catch (Progress.Cancelled e) {
                        throw e;
                    } catch (IOException e) {
                        errors.add(PathUtil.name(original) + ": " + e.getMessage());
                    }
                }
                // Folders the move created go away again, if nothing else is in them.
                for (int i = journal.createdFolders.size() - 1; i >= 0; i--) {
                    String folder = journal.createdFolders.get(i);
                    try {
                        Entry e = to.stat(folder);
                        if (e != null && e.dir && to.list(folder).isEmpty()) to.delete(folder);
                    } catch (IOException ignored) {
                        // An extra empty folder is harmless.
                    }
                }
                return errors;
            }
        };
    }

    public static Step rename(Fs fs, String from, String to) {
        return new Step() {
            @Override public String title() { return "Rename " + PathUtil.name(from); }
            @Override public List<String> undo(Progress progress) throws IOException {
                if (!from.equalsIgnoreCase(to) && fs.stat(from) != null) {
                    throw new IOException(PathUtil.name(from) + " is already in use");
                }
                fs.rename(to, from);
                return new ArrayList<>();
            }
        };
    }

    public static Step trash(String title, List<Trash.Item> items) {
        return new Step() {
            @Override public String title() { return title; }
            @Override public List<String> undo(Progress progress) throws IOException {
                List<String> errors = new ArrayList<>();
                for (Trash.Item item : items) {
                    progress.check();
                    try {
                        if (!item.file.exists()) throw new IOException("No longer in the trash");
                        Trash.restore(item);
                    } catch (IOException e) {
                        errors.add(item.file.getName() + ": " + e.getMessage());
                    }
                }
                return errors;
            }
        };
    }

    private static void makeFolders(Fs fs, String path) throws IOException {
        Entry e = fs.stat(path);
        if (e != null && e.dir) return;
        if (!path.equals("/")) makeFolders(fs, PathUtil.parent(path));
        fs.mkdir(path);
    }
}
