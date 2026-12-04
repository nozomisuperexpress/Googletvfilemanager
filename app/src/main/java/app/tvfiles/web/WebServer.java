package app.tvfiles.web;

import app.tvfiles.core.Conflicts;
import app.tvfiles.core.Entry;
import app.tvfiles.core.Json;
import app.tvfiles.core.Loc;
import app.tvfiles.core.LocalFs;
import app.tvfiles.core.PathUtil;
import app.tvfiles.core.Progress;
import app.tvfiles.core.Sizes;
import app.tvfiles.core.Usage;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UnsupportedEncodingException;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.LongSupplier;

/**
 * Lets a web browser on the home network manage the TV's files, after the PIN shown on the TV
 * has been typed in. Traffic is not encrypted.
 */
public final class WebServer implements Closeable {

    /** What the server needs from the app. */
    public interface Host {
        /** The TV's name, shown on the page. */
        String name();
        /** The shared storage volumes, each as {name, path}. */
        List<String[]> roots();
        /** A file of the web page, such as "index.html". */
        byte[] asset(String name) throws IOException;
        /** Runs file work in its turn, showing it on the TV. Returns what cancels it. */
        Progress start(String title, Work work);
        /** Unpacks an archive beside itself, never overwriting. Returns a summary. */
        String extract(String archive, boolean newFolder, String password, Progress progress)
                throws IOException, NeedsPassword;
        /** Files were changed. */
        void changed();
        /** A small JPEG picture of an image or video file, or null if there is none. */
        default byte[] thumbnail(String path) throws IOException { return null; }
    }

    public interface Work {
        String run(Progress progress) throws Exception;
    }

    /** An archive can't be opened without a password, or the one given is wrong. */
    public static final class NeedsPassword extends Exception {}

    static final String COOKIE = "tvfiles";
    /** Wrong PINs before a pause, and before sign-in closes until sharing is restarted. */
    static final int TRIES = 5, TRIES_IN_ALL = 30;
    static final long PAUSE_MS = 60_000;
    private static final int MAX_JSON = 4 * 1024 * 1024;
    private static final int MAX_SESSIONS = 32;
    private static final int MAX_TASKS = 64;

    private static final class Task {
        final String title;
        volatile Progress progress;
        volatile boolean started, finished, needsPassword;
        volatile String summary, error;

        Task(String title) { this.title = title; }
    }

    private final ServerSocket socket;
    private final Host host;
    private final String pin;
    private final LongSupplier clock;
    private final SharedFiles files;
    private final SecureRandom random = new SecureRandom();
    private final LocalFs local = new LocalFs();
    private final Sizes sizes = new Sizes(id -> local);
    private final ThreadPoolExecutor workers = new ThreadPoolExecutor(0, 32, 30, TimeUnit.SECONDS,
            new SynchronousQueue<>());
    private final Set<Socket> open = new HashSet<>();
    private final Set<String> sessions = new LinkedHashSet<>();
    private final Map<String, Task> tasks = new LinkedHashMap<>();
    private final AtomicInteger transfers = new AtomicInteger();
    private int failures;
    private long pausedUntil;
    private volatile String client;

    /** The server takes ownership of the socket. */
    public WebServer(ServerSocket socket, Host host, String pin) {
        this(socket, host, pin, System::currentTimeMillis);
    }

    WebServer(ServerSocket socket, Host host, String pin, LongSupplier clock) {
        this.socket = socket;
        this.host = host;
        this.pin = pin;
        this.clock = clock;
        this.files = new SharedFiles(host);
        Thread acceptor = new Thread(this::acceptLoop, "web-accept");
        acceptor.setDaemon(true);
        acceptor.start();
    }

    /** A new six-digit PIN. */
    public static String newPin() {
        return String.format(Locale.US, "%06d", new SecureRandom().nextInt(1_000_000));
    }

    public int port() { return socket.getLocalPort(); }
    public String pin() { return pin; }
    /** The address of the last signed-in computer, or null. */
    public String client() { return client; }
    /** Uploads and downloads going on now. */
    public int transfers() { return transfers.get(); }
    /** True once too many wrong PINs have closed sign-in. */
    public synchronized boolean signInClosed() { return failures >= TRIES_IN_ALL; }

    @Override public void close() {
        try { socket.close(); } catch (IOException ignored) { }
        workers.shutdown();
        sizes.close();
        List<Socket> left;
        synchronized (open) { left = new ArrayList<>(open); }
        for (Socket s : left) {
            try { s.close(); } catch (IOException ignored) { }
        }
        synchronized (this) { sessions.clear(); }
    }

    private void acceptLoop() {
        while (!socket.isClosed()) {
            Socket client;
            try {
                client = socket.accept();
            } catch (IOException e) {
                if (socket.isClosed()) return;
                try { Thread.sleep(200); } catch (InterruptedException x) { return; }
                continue;
            }
            synchronized (open) { open.add(client); }
            try {
                workers.execute(() -> serve(client));
            } catch (RejectedExecutionException e) {
                drop(client);
            }
        }
    }

    private void drop(Socket s) {
        synchronized (open) { open.remove(s); }
        try { s.close(); } catch (IOException ignored) { }
    }

    /** Only computers on the same home or private network are answered. */
    static boolean nearby(InetAddress a) {
        if (a.isLoopbackAddress() || a.isSiteLocalAddress() || a.isLinkLocalAddress()) return true;
        byte[] b = a.getAddress();
        // Private IPv6 addresses, and the range used by private overlay networks.
        if (a instanceof Inet6Address) return (b[0] & 0xfe) == 0xfc;
        return (b[0] & 0xff) == 100 && (b[1] & 0xc0) == 64;
    }

    /**
     * True when the page was reached by an address rather than a name. A hostile web site can
     * point its own name at the TV, but it can't make the browser send a bare address.
     */
    static boolean byAddress(String hostHeader) {
        if (hostHeader == null) return false;
        return hostHeader.matches("(\\d{1,3}(\\.\\d{1,3}){3}|\\[[0-9a-fA-F:.%]+\\]|localhost)(:\\d{1,5})?");
    }

    private void serve(Socket client) {
        try {
            client.setSoTimeout(60_000);
            InputStream in = new BufferedInputStream(client.getInputStream(), 64 * 1024);
            OutputStream out = new BufferedOutputStream(client.getOutputStream(), 64 * 1024);
            Request request = Request.read(in);
            request.from = client.getInetAddress();
            Response response = new Response(out);
            try {
                if (!nearby(request.from)) throw new SharedFiles.Refused(403, "Not on this network");
                if (!byAddress(request.headers.get("host"))) {
                    throw new SharedFiles.Refused(403, "Open this page using the TV's address, as shown on the TV");
                }
                route(request, response);
            } catch (SharedFiles.Refused e) {
                response.error(e.status, e.getMessage());
            } catch (IllegalArgumentException | ClassCastException e) {
                response.error(400, "Invalid request");
            } catch (IOException | RuntimeException e) {
                response.error(500, e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
            }
            out.flush();
            // Read what is left (within reason) so the reply is not lost to a connection reset.
            if (!"100-continue".equalsIgnoreCase(request.headers.get("expect"))) {
                byte[] skip = new byte[64 * 1024];
                long limit = 256 * 1024 * 1024;
                int n;
                while (limit > 0 && (n = request.body.read(skip)) > 0) limit -= n;
            }
        } catch (IOException ignored) {
            // The browser went away.
        } finally {
            drop(client);
        }
    }

    // ---- Replies

    private static final class Response {
        private final OutputStream out;
        private boolean started;
        private String cookie;

        Response(OutputStream out) { this.out = out; }

        OutputStream head(int status, String type, long length, String... more) throws IOException {
            started = true;
            StringBuilder b = new StringBuilder("HTTP/1.1 ").append(status).append(' ')
                    .append(status < 300 ? "OK" : "Error").append("\r\n");
            b.append("Content-Type: ").append(type).append("\r\n");
            if (length >= 0) b.append("Content-Length: ").append(length).append("\r\n");
            else b.append("Transfer-Encoding: chunked\r\n");
            b.append("Connection: close\r\n")
                    .append("Cache-Control: no-store\r\n")
                    .append("X-Content-Type-Options: nosniff\r\n")
                    .append("X-Frame-Options: DENY\r\n")
                    .append("Referrer-Policy: no-referrer\r\n")
                    .append("Content-Security-Policy: default-src 'self'; object-src 'none'; base-uri 'none'; ")
                    .append("form-action 'self'; frame-ancestors 'none'\r\n");
            if (cookie != null) b.append("Set-Cookie: ").append(cookie).append("\r\n");
            for (String line : more) b.append(line).append("\r\n");
            b.append("\r\n");
            out.write(b.toString().getBytes(StandardCharsets.US_ASCII));
            return out;
        }

        void send(int status, String type, byte[] body) throws IOException {
            head(status, type, body.length).write(body);
        }

        void json(Object value) throws IOException {
            send(200, "application/json; charset=utf-8", Json.write(value).getBytes(StandardCharsets.UTF_8));
        }

        /** Says what went wrong, unless a reply is already on its way. */
        void error(int status, String message) throws IOException {
            if (started) throw new IOException(message);
            send(status, "application/json; charset=utf-8",
                    Json.write(Json.map("message", message)).getBytes(StandardCharsets.UTF_8));
        }
    }

    /** Sends a reply of unknown length in pieces, so a cut-off download is noticed. */
    private static final class Chunked extends OutputStream {
        private final OutputStream out;
        private final byte[] buffer = new byte[64 * 1024];
        private int held;

        Chunked(OutputStream out) { this.out = out; }

        @Override public void write(int b) throws IOException {
            write(new byte[] {(byte) b}, 0, 1);
        }

        @Override public void write(byte[] data, int offset, int length) throws IOException {
            while (length > 0) {
                int n = Math.min(length, buffer.length - held);
                System.arraycopy(data, offset, buffer, held, n);
                held += n;
                offset += n;
                length -= n;
                if (held == buffer.length) piece();
            }
        }

        private void piece() throws IOException {
            if (held == 0) return;
            out.write((Integer.toHexString(held) + "\r\n").getBytes(StandardCharsets.US_ASCII));
            out.write(buffer, 0, held);
            out.write("\r\n".getBytes(StandardCharsets.US_ASCII));
            held = 0;
        }

        void end() throws IOException {
            piece();
            out.write("0\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
        }
    }

    // ---- Routing

    private void route(Request q, Response r) throws IOException {
        String what = q.method + " " + q.path;
        switch (what) {
            case "GET /":
                asset(r, "index.html", "text/html; charset=utf-8");
                return;
            case "GET /app.js":
                asset(r, "app.js", "text/javascript; charset=utf-8");
                return;
            case "GET /app.css":
                asset(r, "app.css", "text/css; charset=utf-8");
                return;
            case "GET /api/state":
                r.json(Json.map("name", host.name(), "signedIn", signedIn(q)));
                return;
            default:
                break;
        }
        if (!q.method.equals("GET")) fromThisPage(q);
        if (what.equals("POST /api/login")) {
            login(q, r);
            return;
        }
        if (!q.path.startsWith("/api/")) throw new SharedFiles.Refused(404, "Nothing here");
        if (!signedIn(q)) throw new SharedFiles.Refused(401, "Type the PIN shown on the TV");
        client = q.from.getHostAddress();
        switch (what) {
            case "GET /api/roots":
                roots(r);
                break;
            case "GET /api/list":
                list(q, r);
                break;
            case "GET /api/download":
                download(q, r);
                break;
            case "GET /api/zip":
                zip(q, r);
                break;
            case "GET /api/thumb":
                thumbnail(q, r);
                break;
            case "GET /api/sizes":
                sizes(q, r);
                break;
            case "GET /api/usage":
                usage(q, r);
                break;
            case "GET /api/task":
                r.json(describe(task(q.first("id"))));
                break;
            case "PUT /api/upload":
                upload(q, r);
                break;
            case "POST /api/logout":
                synchronized (this) { sessions.remove(q.cookie(COOKIE)); }
                r.json(Json.map());
                break;
            default:
                if (!q.method.equals("POST")) throw new SharedFiles.Refused(404, "Nothing here");
                post(q, r, body(q));
        }
    }

    private void post(Request q, Response r, Map<String, Object> m) throws IOException {
        switch (q.path) {
            case "/api/check": {
                File dir = files.folder(Json.string(m, "dir", null));
                r.json(Json.map("exists", files.existing(dir.getPath(), strings(m, "names")),
                        "free", files.free(dir)));
                break;
            }
            case "/api/folders": {
                String dir = Json.string(m, "dir", null);
                for (Object name : strings(m, "names")) files.makeFolders(dir, (String) name);
                changed();
                r.json(Json.map());
                break;
            }
            case "/api/mkdir":
                files.makeFolder(Json.string(m, "dir", null), Json.string(m, "name", null));
                changed();
                r.json(Json.map());
                break;
            case "/api/rename":
                files.rename(Json.string(m, "path", null), Json.string(m, "name", null));
                changed();
                r.json(Json.map());
                break;
            case "/api/delete": {
                List<File> items = files.chosen(strings(m, "paths"), true);
                boolean permanently = Boolean.TRUE.equals(m.get("permanent"));
                r.json(Json.map("task", run("Delete " + count(items) + " (from the browser)",
                        p -> files.delete(items, permanently, p))));
                break;
            }
            case "/api/transfer": {
                boolean move = Boolean.TRUE.equals(m.get("move"));
                List<File> items = files.chosen(strings(m, "paths"), move);
                File to = files.folder(Json.string(m, "to", null));
                Conflicts.Choice choice = choice(Json.string(m, "conflict", "keep"));
                r.json(Json.map("task", run((move ? "Move " : "Copy ") + count(items) + " (from the browser)",
                        p -> files.transfer(items, to, move, choice, p))));
                break;
            }
            case "/api/extract": {
                File archive = files.item(Json.string(m, "path", null));
                // The folder it unpacks into must be shared too.
                files.folder(archive.getParent());
                boolean newFolder = !Boolean.FALSE.equals(m.get("newFolder"));
                String password = Json.string(m, "password", null);
                r.json(Json.map("task", run("Extract " + archive.getName() + " (from the browser)",
                        p -> host.extract(archive.getPath(), newFolder, password, p))));
                break;
            }
            case "/api/cancel": {
                Task t = task(Json.string(m, "id", null));
                if (t.progress != null) t.progress.cancel();
                r.json(Json.map());
                break;
            }
            default:
                throw new SharedFiles.Refused(404, "Nothing here");
        }
    }

    private static String count(List<File> items) {
        return items.size() == 1 ? items.get(0).getName() : items.size() + " items";
    }

    private static List<?> strings(Map<String, Object> m, String key) throws SharedFiles.Refused {
        Object v = m.get(key);
        if (!(v instanceof List)) throw new SharedFiles.Refused(400, "Invalid request");
        for (Object o : (List<?>) v) {
            if (!(o instanceof String)) throw new SharedFiles.Refused(400, "Invalid request");
        }
        return (List<?>) v;
    }

    private static Conflicts.Choice choice(String s) {
        if ("replace".equals(s)) return Conflicts.Choice.REPLACE;
        if ("skip".equals(s)) return Conflicts.Choice.SKIP;
        return Conflicts.Choice.KEEP_BOTH;
    }

    private static Map<String, Object> body(Request q) throws IOException {
        if (q.body.left() > MAX_JSON) throw new SharedFiles.Refused(413, "Too much at once");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int n;
        while ((n = q.body.read(buffer)) != -1) out.write(buffer, 0, n);
        if (out.size() == 0) return Json.map();
        return Json.object(Json.parse(new String(out.toByteArray(), StandardCharsets.UTF_8)));
    }

    private void asset(Response r, String name, String type) throws IOException {
        r.send(200, type, host.asset(name));
    }

    // ---- Signing in

    /** Requests that change something must come from this page, not from another site. */
    private static void fromThisPage(Request q) throws SharedFiles.Refused {
        String origin = q.headers.get("origin");
        if (!"1".equals(q.headers.get("x-tvfiles"))
                || (origin != null && !origin.equalsIgnoreCase("http://" + q.headers.get("host")))) {
            throw new SharedFiles.Refused(403, "Request refused");
        }
    }

    private synchronized boolean signedIn(Request q) {
        String token = q.cookie(COOKIE);
        return token != null && sessions.contains(token);
    }

    private void login(Request q, Response r) throws IOException {
        Object given = body(q).get("pin");
        String typed = given instanceof String ? ((String) given).replaceAll("\\s", "") : "";
        String token;
        synchronized (this) {
            if (failures >= TRIES_IN_ALL) {
                throw new SharedFiles.Refused(429,
                        "Too many wrong PINs. Turn sharing off and on again on the TV.");
            }
            long wait = pausedUntil - clock.getAsLong();
            if (wait > 0) {
                throw new SharedFiles.Refused(429,
                        "Too many wrong PINs. Wait " + (wait / 1000 + 1) + " seconds.");
            }
            if (!MessageDigest.isEqual(pin.getBytes(StandardCharsets.UTF_8),
                    typed.getBytes(StandardCharsets.UTF_8))) {
                if (++failures % TRIES == 0) pausedUntil = clock.getAsLong() + PAUSE_MS;
                throw new SharedFiles.Refused(403, "That isn't the PIN shown on the TV");
            }
            failures = 0;
            byte[] bytes = new byte[24];
            random.nextBytes(bytes);
            StringBuilder b = new StringBuilder();
            for (byte x : bytes) b.append(String.format(Locale.US, "%02x", x));
            token = b.toString();
            sessions.add(token);
            while (sessions.size() > MAX_SESSIONS) sessions.remove(sessions.iterator().next());
        }
        r.cookie = COOKIE + "=" + token + "; Path=/; HttpOnly; SameSite=Strict";
        client = q.from.getHostAddress();
        r.json(Json.map());
    }

    // ---- Looking

    private void roots(Response r) throws IOException {
        List<Object> out = new ArrayList<>();
        for (SharedFiles.Root root : files.roots()) {
            File dir = new File(root.path);
            out.add(Json.map("name", root.name, "path", dir.getCanonicalPath(),
                    "free", dir.getUsableSpace(), "total", dir.getTotalSpace()));
        }
        r.json(Json.map("roots", out));
    }

    private void list(Request q, Response r) throws IOException {
        File folder = files.folder(q.first("path"));
        List<Object> out = new ArrayList<>();
        for (Entry e : files.list(folder, "1".equals(q.first("hidden")))) {
            out.add(Json.map("name", e.name, "dir", e.dir, "size", e.size, "modified", e.modified));
        }
        r.json(Json.map("path", folder.getPath(), "parent", files.parent(folder),
                "free", files.free(folder), "entries", out));
    }

    private static String imageType(String name) {
        switch (PathUtil.extension(name)) {
            case "jpg": case "jpeg": return "image/jpeg";
            case "png": return "image/png";
            case "gif": return "image/gif";
            case "webp": return "image/webp";
            case "bmp": return "image/bmp";
            default: return null;
        }
    }

    /** Names the file a browser saves, whatever characters it has. */
    static String attachment(String name) {
        StringBuilder plain = new StringBuilder();
        for (char c : name.toCharArray()) {
            plain.append(c < 32 || c > 126 || c == '"' || c == '\\' ? '_' : c);
        }
        try {
            String full = URLEncoder.encode(name, "UTF-8").replace("+", "%20").replace("*", "%2A");
            return "Content-Disposition: attachment; filename=\"" + plain + "\"; filename*=UTF-8''" + full;
        } catch (UnsupportedEncodingException e) {
            throw new AssertionError(e);
        }
    }

    private void download(Request q, Response r) throws IOException {
        File file = files.item(q.first("path"));
        if (file.isDirectory()) throw new SharedFiles.Refused(400, "Folders are downloaded as a ZIP");
        long length = file.length();
        long from = 0;
        long to = length - 1;
        boolean part = false;
        String range = q.headers.get("range");
        if (range != null && range.matches("bytes=\\d{1,18}-\\d{0,18}")) {
            String[] ends = range.substring(6).split("-", 2);
            long first = Long.parseLong(ends[0]);
            if (first < length) {
                from = first;
                if (!ends[1].isEmpty()) to = Math.max(from, Math.min(to, Long.parseLong(ends[1])));
                part = true;
            }
        }
        String shown = "1".equals(q.first("inline")) ? imageType(file.getName()) : null;
        try (InputStream in = new FileInputStream(file)) {
            long skipped = 0;
            while (skipped < from) {
                long n = in.skip(from - skipped);
                if (n <= 0) throw new IOException("Can't read the file");
                skipped += n;
            }
            long left = to - from + 1;
            List<String> more = new ArrayList<>();
            more.add("Accept-Ranges: bytes");
            if (shown == null) more.add(attachment(file.getName()));
            if (part) more.add("Content-Range: bytes " + from + "-" + to + "/" + length);
            transfers.incrementAndGet();
            try {
                OutputStream out = r.head(part ? 206 : 200,
                        shown != null ? shown : "application/octet-stream", left, more.toArray(new String[0]));
                byte[] buffer = new byte[256 * 1024];
                while (left > 0) {
                    int n = in.read(buffer, 0, (int) Math.min(buffer.length, left));
                    if (n < 0) throw new IOException("The file changed while being sent");
                    out.write(buffer, 0, n);
                    left -= n;
                }
            } finally {
                transfers.decrementAndGet();
            }
        }
    }

    private void zip(Request q, Response r) throws IOException {
        List<File> items = files.chosen(q.all("path"), false);
        String name = items.size() == 1 ? items.get(0).getName() + ".zip" : "TV files.zip";
        transfers.incrementAndGet();
        try {
            Chunked out = new Chunked(r.head(200, "application/zip", -1, attachment(name)));
            files.zip(items, out);
            // Only a complete file gets the closing mark.
            out.end();
        } finally {
            transfers.decrementAndGet();
        }
    }

    private void thumbnail(Request q, Response r) throws IOException {
        File file = files.item(q.first("path"));
        byte[] picture = file.isFile() ? host.thumbnail(file.getPath()) : null;
        if (picture == null) throw new SharedFiles.Refused(404, "No picture for this file");
        r.send(200, "image/jpeg", picture);
    }

    /** What the browser can't say: files were changed from here. */
    private void changed() {
        sizes.invalidate();
        host.changed();
    }

    private static Loc place(File folder) { return new Loc(LocalFs.ID, folder.getPath()); }

    /**
     * What the folders inside a folder hold, as far as it has been measured. The browser asks
     * again until done; "fresh" asks for everything to be measured anew.
     */
    private void sizes(Request q, Response r) throws IOException {
        File folder = files.folder(q.first("path"));
        if ("1".equals(q.first("fresh"))) sizes.invalidate();
        Loc at = place(folder);
        List<Loc> wanted = Sizes.folders(at, files.list(folder, "1".equals(q.first("hidden"))));
        sizes.want(wanted);
        boolean done = true;
        Map<String, Object> out = new LinkedHashMap<>();
        for (Loc loc : wanted) {
            // Asked before reading, so a result arriving in between is only fetched again.
            done &= sizes.fresh(loc);
            Usage.Folder f = sizes.get(loc);
            if (f != null) {
                out.put(PathUtil.name(loc.path),
                        Json.map("bytes", f.bytes, "items", f.items(), "unreadable", f.unreadable));
            }
        }
        r.json(Json.map("folders", out, "done", done));
    }

    /** What a folder or drive is made of, for the storage chart. */
    private void usage(Request q, Response r) throws IOException {
        File folder = files.folder(q.first("path"));
        if ("1".equals(q.first("fresh"))) sizes.invalidate();
        Loc at = place(folder);
        if (!sizes.fresh(at)) {
            sizes.want(Collections.singletonList(at));
            r.json(Json.map("done", false, "looked", sizes.looked()));
            return;
        }
        Usage.Folder measured = sizes.get(at);
        String parent = files.parent(folder);
        long total = parent == null ? folder.getTotalSpace() : -1;
        long free = parent == null ? folder.getUsableSpace() : -1;
        List<Object> parts = new ArrayList<>();
        // Hidden items and the trash take room too, so everything is listed here.
        for (Usage.Part p : Usage.parts(measured, local.list(folder.getPath()), total, free)) {
            parts.add(Json.map("name", p.name, "kind", p.kind, "bytes", p.bytes, "items", p.items));
        }
        List<Object> types = new ArrayList<>();
        for (int i = 0; i < Usage.TYPES.length; i++) {
            if (measured.types[i] > 0) types.add(Json.map("name", Usage.TYPES[i], "bytes", measured.types[i]));
        }
        r.json(Json.map("done", true, "path", folder.getPath(), "parent", parent,
                "bytes", measured.bytes, "items", measured.items(), "unreadable", measured.unreadable,
                "parts", parts, "types", types));
    }

    // ---- Receiving

    private void upload(Request q, Response r) throws IOException {
        if (!q.headers.containsKey("content-length")) {
            throw new SharedFiles.Refused(411, "The size of the file is missing");
        }
        long modified;
        try {
            modified = Long.parseLong(String.valueOf(q.first("modified")));
        } catch (NumberFormatException e) {
            modified = 0;
        }
        if ("100-continue".equalsIgnoreCase(q.headers.get("expect"))) {
            r.out.write("HTTP/1.1 100 Continue\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
            r.out.flush();
            q.headers.remove("expect");
        }
        transfers.incrementAndGet();
        try {
            String saved = files.receive(q.first("dir"), q.first("name"), q.body, q.body.left(), modified,
                    choice(q.first("conflict")));
            if (saved != null) changed();
            r.json(Json.map("saved", saved));
        } finally {
            transfers.decrementAndGet();
        }
    }

    // ---- Longer work

    private interface Body {
        String run(Progress progress) throws Exception;
    }

    private String run(String title, Body body) {
        Task t = new Task(title);
        byte[] bytes = new byte[8];
        random.nextBytes(bytes);
        StringBuilder id = new StringBuilder();
        for (byte x : bytes) id.append(String.format(Locale.US, "%02x", x));
        synchronized (tasks) {
            tasks.put(id.toString(), t);
            while (tasks.size() > MAX_TASKS) tasks.remove(tasks.keySet().iterator().next());
        }
        Progress cancel = host.start(title, progress -> {
            t.progress = progress;
            t.started = true;
            try {
                t.summary = body.run(progress);
                return t.summary;
            } catch (NeedsPassword e) {
                t.needsPassword = true;
                return "Waiting for the password in the browser";
            } catch (Progress.Cancelled e) {
                t.error = "Cancelled";
                throw e;
            } catch (Exception | LinkageError | OutOfMemoryError e) {
                t.error = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                throw e;
            } finally {
                // Sizes are out of date before the browser hears that the job is over.
                changed();
                t.finished = true;
            }
        });
        if (t.progress == null) t.progress = cancel;
        return id.toString();
    }

    private Task task(String id) throws SharedFiles.Refused {
        Task t;
        synchronized (tasks) { t = tasks.get(id); }
        if (t == null) throw new SharedFiles.Refused(404, "That job is no longer known");
        return t;
    }

    private static Map<String, Object> describe(Task t) {
        Progress p = t.progress;
        // Cancelled on the TV before its turn came.
        boolean never = !t.started && p != null && p.isCancelled();
        return Json.map("title", t.title, "finished", t.finished || never,
                "needsPassword", t.needsPassword, "summary", t.summary,
                "error", never ? "Cancelled" : t.error,
                "started", t.started,
                "done", p == null ? 0 : p.doneBytes(), "total", p == null ? -1 : p.totalBytes(),
                "current", p == null ? "" : p.current());
    }
}
