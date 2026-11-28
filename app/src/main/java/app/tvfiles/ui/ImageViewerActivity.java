package app.tvfiles.ui;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;
import app.tvfiles.core.Entry;
import app.tvfiles.core.Fs;
import app.tvfiles.core.PathUtil;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Full-screen pictures. Left and right move through the folder. */
public final class ImageViewerActivity extends Activity {
    private static Fs fs;
    private static List<String> paths = new ArrayList<>();
    private static int start;

    private final ExecutorService loader = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private ImageView image;
    private TextView caption;
    private int index;
    private volatile int generation;

    static void show(Activity from, Fs storage, List<String> images, int first) {
        fs = storage;
        paths = images;
        start = Math.max(0, first);
        from.startActivity(new Intent(from, ImageViewerActivity.class));
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (fs == null || paths.isEmpty()) {
            finish();
            return;
        }
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(0xFF000000);
        image = new ImageView(this);
        image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        root.addView(image);
        caption = Ui.text(this, "", 13, Ui.TEXT);
        caption.setBackgroundColor(0xAA000000);
        caption.setPadding(Ui.dp(this, 16), Ui.dp(this, 8), Ui.dp(this, 16), Ui.dp(this, 8));
        root.addView(caption, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL));
        setContentView(root);
        index = Math.min(start, paths.size() - 1);
        load();
    }

    private void load() {
        int wanted = ++generation;
        String path = paths.get(index);
        String label = PathUtil.name(path) + "   " + (index + 1) + " / " + paths.size();
        caption.setText(label + "   Loading…");
        Fs storage = fs;
        DisplayMetrics screen = getResources().getDisplayMetrics();
        int size = Math.max(screen.widthPixels, screen.heightPixels);
        loader.execute(() -> {
            if (wanted != generation) return;
            Bitmap b = null;
            try {
                Entry e = storage.stat(path);
                if (e != null) b = Thumbs.decode(storage, path, e.size, size, true);
            } catch (IOException | RuntimeException | OutOfMemoryError ignored) {
                // Reported below.
            }
            Bitmap result = b;
            main.post(() -> {
                if (wanted != generation || isDestroyed()) return;
                image.setImageBitmap(result);
                caption.setText(result == null ? label + "   Can't show this image" : label);
            });
        });
    }

    private void step(int by) {
        index = Math.floorMod(index + by, paths.size());
        load();
    }

    @Override public boolean onKeyDown(int key, KeyEvent event) {
        switch (key) {
            case KeyEvent.KEYCODE_DPAD_LEFT:
                step(-1);
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                step(1);
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
                caption.setVisibility(caption.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE);
                return true;
            default:
                return super.onKeyDown(key, event);
        }
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN
                && (event.getButtonState() & MotionEvent.BUTTON_SECONDARY) != 0) {
            finish();
        } else if (event.getActionMasked() == MotionEvent.ACTION_UP && !isFinishing()) {
            step(event.getX() < image.getWidth() / 3f ? -1 : 1);
        }
        return true;
    }

    @Override protected void onDestroy() {
        generation++;
        loader.shutdownNow();
        super.onDestroy();
    }
}
