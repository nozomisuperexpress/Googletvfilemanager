package app.tvfiles.core;

/** Progress and cancellation shared by all long-running work. */
public class Progress {
    public static final class Cancelled extends java.io.IOException {
        public Cancelled() { super("Cancelled"); }
    }

    private volatile boolean cancelled;
    private volatile String current = "";
    private volatile long doneBytes;
    private volatile long totalBytes = -1;

    public void cancel() { cancelled = true; }
    public boolean isCancelled() { return cancelled; }
    public void check() throws Cancelled { if (cancelled) throw new Cancelled(); }

    public String current() { return current; }
    public long doneBytes() { return doneBytes; }
    public long totalBytes() { return totalBytes; }

    public void setCurrent(String name) { current = name; changed(); }
    public void setTotal(long total) { totalBytes = total; changed(); }
    public void setDone(long done) { doneBytes = done; changed(); }
    public synchronized void add(long bytes) { doneBytes += bytes; changed(); }

    /** Override to observe updates. Called often, from worker threads. */
    protected void changed() {}
}
