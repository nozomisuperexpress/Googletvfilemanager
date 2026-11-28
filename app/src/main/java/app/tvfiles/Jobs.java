package app.tvfiles;

import android.content.Context;
import android.content.Intent;
import android.util.Log;
import app.tvfiles.core.Progress;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Background work with progress. File operations queue up; network sends run alongside. */
public final class Jobs {
    public final class Job extends Progress {
        public final String title;
        private volatile boolean running;

        private Job(String title) { this.title = title; }

        public boolean running() { return running; }

        /** Ends a job; the summary is shown to the user. */
        public void finish(String summary) {
            synchronized (Jobs.this) {
                if (!active.remove(this)) return;
                reports.add(title + ": " + summary);
                generation++;
            }
        }
    }

    public interface Work {
        /** Returns a short summary. */
        String run(Job job) throws Exception;
    }

    private final Context context;
    private final List<Job> active = new ArrayList<>();
    private final List<String> reports = new ArrayList<>();
    private int generation;
    private final ExecutorService files = Executors.newSingleThreadExecutor();
    private final ExecutorService network = Executors.newCachedThreadPool();

    Jobs(Context context) { this.context = context; }

    public synchronized List<Job> active() { return new ArrayList<>(active); }
    /** Changes whenever a job ends, so the screen knows to refresh. */
    public synchronized int generation() { return generation; }

    public synchronized List<String> takeReports() {
        List<String> out = new ArrayList<>(reports);
        reports.clear();
        return out;
    }

    public Job run(String title, Work work) { return start(files, title, work); }

    /** Says that files changed outside a job, so the screen refreshes. */
    public synchronized void touch() { generation++; }
    public void runNetwork(String title, Work work) { start(network, title, work); }

    private Job start(ExecutorService executor, String title, Work work) {
        Job job = external(title);
        job.running = false;
        executor.execute(() -> {
            job.running = true;
            String summary;
            try {
                job.check();
                summary = work.run(job);
            } catch (Progress.Cancelled e) {
                summary = "Cancelled";
            } catch (Exception | OutOfMemoryError | LinkageError e) {
                Log.w("TVFiles", title, e);
                summary = job.isCancelled() ? "Cancelled" : "Failed. "
                        + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
            }
            job.finish(summary);
        });
        return job;
    }

    /** A job driven by someone else, who must call finish. */
    public Job external(String title) {
        Job job = new Job(title);
        job.running = true;
        synchronized (this) { active.add(job); }
        keepAlive();
        return job;
    }

    /** Starts the foreground service, which stops itself when nothing needs it. */
    public void keepAlive() {
        try {
            context.startForegroundService(new Intent(context, TransferService.class));
        } catch (RuntimeException e) {
            Log.w("TVFiles", "Foreground service unavailable", e);
        }
    }
}
