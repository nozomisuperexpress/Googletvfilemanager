package app.tvfiles;

import android.graphics.Bitmap;
import android.media.ThumbnailUtils;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.util.Size;
import app.tvfiles.archive.Extractor;
import app.tvfiles.core.Conflicts;
import app.tvfiles.core.Format;
import app.tvfiles.core.LocalFs;
import app.tvfiles.core.PathUtil;
import app.tvfiles.core.Progress;
import app.tvfiles.core.Usage;
import app.tvfiles.localsend.Discovery;
import app.tvfiles.web.WebServer;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Semaphore;
import java.util.function.Consumer;

/**
 * "Share to PC": the page a web browser uses to manage this TV's files. It is off until turned
 * on, and a new PIN is made each time.
 */
public final class WebShare implements WebServer.Host {
    private static final int FIRST_PORT = 8080;
    private static final int PORTS = 10;
    private static final long SETTLE_MS = 1500;

    private final App app;
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile WebServer server;
    private volatile boolean refreshWaiting;

    WebShare(App app) { this.app = app; }

    /** The running server, or null while sharing is off. */
    public WebServer server() { return server; }

    public boolean on() { return server != null; }

    /** What to type into the browser; empty without a home network connection. */
    public List<String> addresses() {
        List<String> out = new ArrayList<>();
        WebServer running = server;
        if (running == null) return out;
        for (String ip : Discovery.addresses()) out.add("http://" + ip + ":" + running.port());
        return out;
    }

    /** Turns sharing on, then tells done on the screen's thread: null, or what went wrong. */
    public void start(Consumer<String> done) {
        new Thread(() -> {
            String problem = open();
            main.post(() -> {
                if (problem == null) app.jobs().keepAlive();
                done.accept(problem);
            });
        }, "web-start").start();
    }

    private synchronized String open() {
        if (server != null) return null;
        IOException last = null;
        // The usual port if it is free, a neighbour if not, and any port as a last resort.
        for (int i = 0; i <= PORTS; i++) {
            ServerSocket socket = null;
            try {
                socket = new ServerSocket();
                socket.setReuseAddress(true);
                socket.bind(new InetSocketAddress(i < PORTS ? FIRST_PORT + i : 0), 50);
                server = new WebServer(socket, this, WebServer.newPin());
                return null;
            } catch (IOException e) {
                last = e;
                if (socket != null) {
                    try { socket.close(); } catch (IOException ignored) { }
                }
            }
        }
        return "Sharing couldn't start: " + (last == null ? "no free port" : last.getMessage());
    }

    public synchronized void stop() {
        WebServer running = server;
        server = null;
        if (running != null) running.close();
    }

    // ---- What the server needs

    @Override public String name() {
        String name = android.provider.Settings.Global.getString(app.getContentResolver(), "device_name");
        return name == null || name.trim().isEmpty() ? Build.MODEL : name;
    }

    @Override public List<String[]> roots() {
        List<String[]> out = new ArrayList<>();
        for (Places.Volume v : app.places().volumes()) out.add(new String[] {v.name, v.path});
        return out;
    }

    @Override public byte[] asset(String name) throws IOException {
        try (InputStream in = app.getAssets().open("web/" + name)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[16 * 1024];
            int n;
            while ((n = in.read(buffer)) != -1) out.write(buffer, 0, n);
            return out.toByteArray();
        }
    }

    /** Recently made thumbnails, so scrolling back doesn't decode the pictures again. */
    private final LruCache<String, byte[]> thumbnails = new LruCache<String, byte[]>(8 * 1024 * 1024) {
        @Override protected int sizeOf(String key, byte[] value) { return value.length + 1; }
    };
    /** Decoding takes much memory, and a browser asks for many at once. */
    private final Semaphore decoding = new Semaphore(2);

    @Override public byte[] thumbnail(String path) throws IOException {
        File file = new File(path);
        boolean video = Usage.type(file.getName()) == 0;
        if (!video && !Format.isImage(file.getName())) return null;
        String key = path + "\n" + file.length() + "\n" + file.lastModified();
        byte[] made = thumbnails.get(key);
        if (made != null) return made.length == 0 ? null : made;
        decoding.acquireUninterruptibly();
        try {
            Size size = new Size(256, 256);
            Bitmap picture = video ? ThumbnailUtils.createVideoThumbnail(file, size, null)
                    : ThumbnailUtils.createImageThumbnail(file, size, null);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            picture.compress(Bitmap.CompressFormat.JPEG, 80, out);
            picture.recycle();
            made = out.toByteArray();
        } catch (IOException | RuntimeException | OutOfMemoryError e) {
            // Remembered as having none; the page shows an icon.
            made = new byte[0];
        } finally {
            decoding.release();
        }
        thumbnails.put(key, made);
        return made.length == 0 ? null : made;
    }

    @Override public Progress start(String title, WebServer.Work work) {
        return app.jobs().run(title, work::run);
    }

    @Override public String extract(String archive, boolean newFolder, String password, Progress progress)
            throws IOException, WebServer.NeedsPassword {
        LocalFs fs = new LocalFs();
        File file = new File(archive);
        File into = file.getParentFile();
        if (newFolder) {
            String base = PathUtil.baseName(file.getName());
            if (base.endsWith(".7z")) base = PathUtil.baseName(base);
            File beside = into;
            into = new File(beside, PathUtil.uniqueName(base, true, n -> new File(beside, n).exists()));
            fs.mkdir(into.getPath());
        }
        // The browser can't be asked part way through, so nothing is ever overwritten.
        Conflicts keep = (name, existing, incoming, canReplace) ->
                new Conflicts.Decision(Conflicts.Choice.KEEP_BOTH, true);
        boolean[] ask = new boolean[1];
        try {
            Extractor.Result r = new Extractor(fs, archive, fs, into.getPath(), keep, progress)
                    .run((name, wrong) -> {
                        if (!wrong && password != null) return password;
                        ask[0] = true;
                        return null;
                    });
            if (!r.errors.isEmpty()) throw new IOException(String.join("\n", r.errors));
            return "Extracted " + r.files + " file(s)";
        } catch (Progress.Cancelled e) {
            if (ask[0]) throw new WebServer.NeedsPassword();
            throw e;
        } finally {
            // Only goes if nothing was put in it.
            if (newFolder) into.delete();
        }
    }

    /** Refreshes the TV's screen shortly after changes, once for a whole burst of uploads. */
    @Override public void changed() {
        if (refreshWaiting) return;
        refreshWaiting = true;
        main.postDelayed(() -> {
            refreshWaiting = false;
            app.jobs().touch();
        }, SETTLE_MS);
    }
}
