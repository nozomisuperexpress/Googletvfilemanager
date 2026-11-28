package app.tvfiles.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ImageDecoder;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import app.tvfiles.core.Entry;
import app.tvfiles.core.Fs;
import app.tvfiles.core.LocalFs;
import app.tvfiles.localsend.Identity;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.LinkedBlockingDeque;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Image thumbnails, loaded in the background and cached in memory and on disk. */
final class Thumbs {
    private static final int MAX_BYTES = 32 * 1024 * 1024;
    private static final long DISK_LIMIT = 150L * 1024 * 1024;

    private final File dir;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final LruCache<String, Bitmap> memory;
    private final Set<String> waiting = new HashSet<>();
    private final Set<String> failed = new HashSet<>();
    private final ThreadPoolExecutor local = pool(2);
    private final ThreadPoolExecutor network = pool(1);

    Thumbs(Context context) {
        dir = new File(context.getCacheDir(), "thumbs");
        dir.mkdirs();
        int size = (int) Math.min(MAX_BYTES, Runtime.getRuntime().maxMemory() / 6);
        memory = new LruCache<String, Bitmap>(size) {
            @Override protected int sizeOf(String key, Bitmap value) { return value.getByteCount(); }
        };
        local.execute(this::trim);
    }

    /** Newest requests run first, so what is on screen loads before what scrolled away. */
    private static ThreadPoolExecutor pool(int threads) {
        LinkedBlockingDeque<Runnable> queue = new LinkedBlockingDeque<Runnable>() {
            @Override public boolean offer(Runnable r) { return super.offerFirst(r); }
        };
        ThreadPoolExecutor e = new ThreadPoolExecutor(threads, threads, 30, TimeUnit.SECONDS, queue);
        e.allowCoreThreadTimeOut(true);
        return e;
    }

    /** Returns the thumbnail if ready; otherwise loads it and runs done later. UI thread only. */
    Bitmap get(Fs fs, String path, Entry entry, int pixels, Runnable done) {
        int size = pixels <= 96 ? 96 : pixels <= 192 ? 192 : 384;
        String key = fs.id() + "\n" + path + "\n" + entry.size + "\n" + entry.modified + "\n" + size;
        Bitmap ready = memory.get(key);
        if (ready != null || failed.contains(key) || !waiting.add(key)) return ready;
        ThreadPoolExecutor pool = LocalFs.ID.equals(fs.id()) ? local : network;
        pool.execute(() -> {
            Bitmap b = null;
            try {
                b = load(fs, path, entry, size, key);
            } catch (IOException | RuntimeException | OutOfMemoryError ignored) {
                // The generic icon is shown instead.
            }
            Bitmap result = b;
            main.post(() -> {
                waiting.remove(key);
                if (result == null) failed.add(key);
                else memory.put(key, result);
                done.run();
            });
        });
        return null;
    }

    void forgetFailures() { failed.clear(); }

    private Bitmap load(Fs fs, String path, Entry entry, int size, String key) throws IOException {
        File cached = new File(dir, Identity.hash(key.getBytes(StandardCharsets.UTF_8)));
        if (cached.isFile()) {
            Bitmap b = BitmapFactory.decodeFile(cached.getPath());
            if (b != null) return b;
        }
        Bitmap b = decode(fs, path, entry.size, size, false);
        try (OutputStream out = new FileOutputStream(cached)) {
            b.compress(b.hasAlpha() ? Bitmap.CompressFormat.PNG : Bitmap.CompressFormat.JPEG, 85, out);
        } catch (IOException e) {
            cached.delete();
        }
        return b;
    }

    /** Decodes an image scaled to fit within a square of the given size, honouring rotation. */
    static Bitmap decode(Fs fs, String path, long length, int size, boolean forDisplay) throws IOException {
        ImageDecoder.Source source;
        if (LocalFs.ID.equals(fs.id())) {
            source = ImageDecoder.createSource(new File(path));
        } else {
            if (length > 40L * 1024 * 1024) throw new IOException("Image is too large to load over the network");
            ByteArrayOutputStream bytes = new ByteArrayOutputStream((int) Math.max(length, 32));
            try (InputStream in = fs.openRead(path)) {
                byte[] buffer = new byte[64 * 1024];
                int n;
                while ((n = in.read(buffer)) != -1) {
                    bytes.write(buffer, 0, n);
                    if (bytes.size() > 40 * 1024 * 1024) throw new IOException("Image too large");
                }
            }
            source = ImageDecoder.createSource(ByteBuffer.wrap(bytes.toByteArray()));
        }
        return ImageDecoder.decodeBitmap(source, (decoder, info, s) -> {
            int w = info.getSize().getWidth();
            int h = info.getSize().getHeight();
            float scale = Math.min(1f, (float) size / Math.max(w, h));
            decoder.setTargetSize(Math.max(1, Math.round(w * scale)), Math.max(1, Math.round(h * scale)));
            if (!forDisplay) decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
        });
    }

    private void trim() {
        File[] files = dir.listFiles();
        if (files == null) return;
        long total = 0;
        Arrays.sort(files, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        for (File f : files) {
            total += f.length();
            if (total > DISK_LIMIT) f.delete();
        }
    }
}
