package app.tvfiles.core;

import java.util.ArrayDeque;
import java.util.Deque;

/** Transfer speed over the last few seconds, and the time left at that speed. */
public final class Rate {
    private static final long WINDOW_MS = 5000;
    private final Deque<long[]> samples = new ArrayDeque<>();

    public synchronized void sample(long timeMs, long doneBytes) {
        samples.add(new long[] {timeMs, doneBytes});
        while (samples.size() > 2 && timeMs - samples.peekFirst()[0] > WINDOW_MS) samples.removeFirst();
    }

    /** Bytes per second, or 0 until it can be measured. */
    public synchronized long perSecond() {
        if (samples.size() < 2) return 0;
        long[] a = samples.peekFirst(), b = samples.peekLast();
        long ms = b[0] - a[0];
        return ms < 300 ? 0 : Math.max(0, (b[1] - a[1]) * 1000 / ms);
    }

    /** Seconds remaining, or -1 if unknown. */
    public long secondsLeft(long done, long total) {
        long speed = perSecond();
        return speed <= 0 || total < done ? -1 : (total - done + speed - 1) / speed;
    }

    public static String time(long seconds) {
        if (seconds < 0) return "";
        if (seconds < 60) return seconds + " s";
        if (seconds < 3600) return seconds / 60 + " min " + seconds % 60 + " s";
        return seconds / 3600 + " h " + seconds % 3600 / 60 + " min";
    }
}
