package app.tvfiles;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Handler;
import android.os.Looper;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Lets background work ask the user a question. A question waits until the app is on screen,
 * and is shown again if the screen changes before it is answered.
 */
public final class Prompts {
    public interface Builder<T> {
        AlertDialog.Builder build(Activity activity, Consumer<T> answer);
    }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final List<Question<?>> QUEUE = new ArrayList<>();
    private static Activity current;

    public static final class Question<T> {
        private final Builder<T> builder;
        private final T fallback;
        private final CountDownLatch latch = new CountDownLatch(1);
        private volatile T value;
        private volatile boolean withdrawn;
        private AlertDialog dialog;

        private Question(Builder<T> builder, T fallback) {
            this.builder = builder;
            this.fallback = fallback;
            this.value = fallback;
        }

        public void withdraw() {
            withdrawn = true;
            latch.countDown();
            MAIN.post(() -> finish(this));
        }

        /** Blocks a worker thread. A timeout of zero waits indefinitely. */
        public T await(long timeoutMs, BooleanSupplier cancelled) {
            long end = System.currentTimeMillis() + timeoutMs;
            try {
                while (!latch.await(200, TimeUnit.MILLISECONDS)) {
                    if ((cancelled != null && cancelled.getAsBoolean())
                            || (timeoutMs > 0 && System.currentTimeMillis() > end)) {
                        withdraw();
                    }
                }
            } catch (InterruptedException e) {
                withdraw();
                Thread.currentThread().interrupt();
            }
            return withdrawn ? fallback : value;
        }
    }

    private Prompts() {}

    /** A dialog heading that can run to several lines. */
    public static TextView heading(Activity activity, String text) {
        TextView view = new TextView(activity);
        view.setText(text);
        view.setTextSize(15);
        int pad = Math.round(20 * activity.getResources().getDisplayMetrics().density);
        view.setPadding(pad, pad, pad, pad / 2);
        return view;
    }

    public static <T> Question<T> post(Builder<T> builder, T fallback) {
        Question<T> q = new Question<>(builder, fallback);
        MAIN.post(() -> {
            QUEUE.add(q);
            pump();
        });
        return q;
    }

    static void resumed(Activity a) {
        current = a;
        MAIN.post(Prompts::pump);
    }

    static void paused(Activity a) {
        if (current != a) return;
        current = null;
        for (Question<?> q : QUEUE) {
            if (q.dialog != null) {
                q.dialog.dismiss();
                q.dialog = null;
            }
        }
    }

    private static void pump() {
        if (current == null || current.isFinishing() || QUEUE.isEmpty()) return;
        show(QUEUE.get(0));
    }

    private static <T> void show(Question<T> q) {
        if (q.dialog != null) return;
        if (q.withdrawn) {
            finish(q);
            return;
        }
        AlertDialog.Builder b = q.builder.build(current, answer -> {
            q.value = answer;
            q.latch.countDown();
            MAIN.post(() -> finish(q));
        });
        b.setOnCancelListener(d -> {
            q.latch.countDown();
            finish(q);
        });
        q.dialog = b.show();
        q.dialog.setCanceledOnTouchOutside(false);
    }

    private static void finish(Question<?> q) {
        if (q.dialog != null) {
            q.dialog.dismiss();
            q.dialog = null;
        }
        if (QUEUE.remove(q)) pump();
    }
}
