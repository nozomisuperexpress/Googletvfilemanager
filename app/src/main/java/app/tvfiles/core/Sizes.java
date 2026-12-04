package app.tvfiles.core;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * Measures folders in the background, one at a time, and remembers the results. The folder asked
 * for last is measured first, so what is on screen fills in before what was left behind. After
 * files change, old results are still offered until new ones replace them.
 */
public final class Sizes {
    private static final class Known {
        final Usage.Folder folder;
        final long age;

        Known(Usage.Folder folder, long age) {
            this.folder = folder;
            this.age = age;
        }
    }

    private final Function<String, Fs> storage;
    private final Map<Loc, Known> known = new HashMap<>();
    /** Waiting to be measured; the last is next. */
    private final LinkedHashSet<Loc> waiting = new LinkedHashSet<>();
    private Runnable listener;
    private Thread worker;
    private Progress current;
    private long age;
    private boolean closed;

    public Sizes(Function<String, Fs> storage) { this.storage = storage; }

    /** Called from the measuring thread each time a result arrives. */
    public synchronized void setListener(Runnable changed) { listener = changed; }

    /** The newest result for a folder, perhaps from before the latest change, or null. */
    public synchronized Usage.Folder get(Loc folder) {
        Known k = find(folder);
        return k == null ? null : k.folder;
    }

    /** True once a folder has been measured since files last changed. */
    public synchronized boolean fresh(Loc folder) {
        Known k = find(folder);
        return k != null && k.age == age;
    }

    /** Asks for folders to be measured, if they haven't been. The first given is done first. */
    public synchronized void want(List<Loc> folders) {
        if (closed) return;
        for (int i = folders.size() - 1; i >= 0; i--) {
            Loc folder = folders.get(i);
            if (fresh(folder)) continue;
            waiting.remove(folder);
            waiting.add(folder);
        }
        if (waiting.isEmpty()) return;
        if (worker == null) {
            worker = new Thread(this::work, "folder-sizes");
            worker.setDaemon(true);
            worker.setPriority(Thread.MIN_PRIORITY + 1);
            worker.start();
        }
        notifyAll();
    }

    /** Files have changed: everything is worth measuring again when next asked for. */
    public synchronized void invalidate() { age++; }

    /** Items looked at so far in the folder being measured. */
    public synchronized long looked() { return current == null ? 0 : current.doneBytes(); }

    /** Stops measuring and forgets what was waiting. */
    public synchronized void stop() {
        waiting.clear();
        if (current != null) current.cancel();
    }

    public synchronized void close() {
        closed = true;
        stop();
        known.clear();
        notifyAll();
    }

    /** The newest result covering a folder: its own, or part of one for a folder above it. */
    private Known find(Loc folder) {
        Known best = null;
        for (Loc at = folder; ; at = at.parent()) {
            Known k = known.get(at);
            if (k != null && (best == null || k.age > best.age)) {
                Usage.Folder inside = k.folder.find(folder.path.substring(at.path.length()));
                if (inside != null) best = new Known(inside, k.age);
            }
            if (at.path.equals("/") || !at.path.startsWith("/")) return best;
        }
    }

    private synchronized Loc next() throws InterruptedException {
        while (true) {
            if (closed) return null;
            if (!waiting.isEmpty()) {
                Loc last = null;
                for (Loc loc : waiting) last = loc;
                waiting.remove(last);
                if (!fresh(last)) return last;
                continue;
            }
            wait();
        }
    }

    private void work() {
        try {
            Loc folder;
            while ((folder = next()) != null) measure(folder);
        } catch (InterruptedException ignored) {
            // The app is closing.
        }
    }

    private void measure(Loc folder) {
        Progress progress = new Progress();
        long started;
        synchronized (this) {
            current = progress;
            started = age;
        }
        Usage.Folder result;
        try {
            Fs fs = storage.apply(folder.fs);
            if (fs == null) return;
            result = Usage.scan(fs, folder.path, progress);
        } catch (Progress.Cancelled e) {
            return;
        } catch (RuntimeException | StackOverflowError | OutOfMemoryError e) {
            result = new Usage.Folder();
            result.unreadable = 1;
        } finally {
            synchronized (this) { current = null; }
        }
        Runnable tell;
        synchronized (this) {
            if (closed) return;
            // Older results for folders inside this one are now out of date.
            String below = PathUtil.join(folder.path, "");
            for (Iterator<Map.Entry<Loc, Known>> i = known.entrySet().iterator(); i.hasNext(); ) {
                Map.Entry<Loc, Known> e = i.next();
                if (e.getKey().fs.equals(folder.fs) && e.getKey().path.startsWith(below)
                        && e.getValue().age <= started) {
                    i.remove();
                }
            }
            known.put(folder, new Known(result, started));
            tell = listener;
        }
        if (tell != null) tell.run();
    }

    /** The folders among some entries, as places to measure. */
    public static List<Loc> folders(Loc at, List<Entry> entries) {
        List<Loc> out = new ArrayList<>();
        for (Entry e : entries) if (e.dir && !e.link) out.add(e.at(at));
        return out;
    }
}
