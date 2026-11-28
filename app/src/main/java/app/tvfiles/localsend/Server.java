package app.tvfiles.localsend;

import app.tvfiles.core.Json;
import app.tvfiles.core.Progress;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** The receiving side of LocalSend protocol v2: a deliberately small HTTP server. */
public final class Server implements Closeable {

    public interface Host {
        Device self();
        /** Null or empty when no PIN is required. */
        String pin();
        void seen(Device peer);
        /** Blocks until the user decides. Returns null to decline. */
        Approval approve(Device sender, Map<String, Item> files) throws Exception;
        /** The sender gave up while approve was still waiting. */
        void withdrawn();
        /** A text message arrived. Returns false to refuse it. */
        default boolean message(Device sender, String text) { return false; }
    }

    public interface Approval {
        /** Whether this file was accepted; the sender is not asked for the others. */
        default boolean wants(Item file) { return true; }
        Output open(Item file) throws IOException;
        Progress progress();
        /** Called exactly once when the session ends. */
        void finished(int received, String problem);
    }

    public interface Output {
        void write(byte[] buffer, int offset, int length) throws IOException;
        void commit() throws IOException;
        void abort();
    }

    private static final int MAX_JSON = 8 * 1024 * 1024;
    private static final long PIN_LOCK_MS = 5 * 60 * 1000;

    private static final class Session {
        final String id = UUID.randomUUID().toString();
        String ip;
        Approval approval;
        final Map<String, Item> pending = new LinkedHashMap<>();
        final Map<String, String> tokens = new HashMap<>();
        final Set<String> active = new HashSet<>();
        long touched;
        int received;
        String problem;
    }

    private static final class Request {
        String method;
        String path;
        final Map<String, String> query = new HashMap<>();
        final Map<String, String> headers = new HashMap<>();
        Body body;
        String ip;
        OutputStream out;

        /** Tells a waiting client to go ahead, then returns the body. */
        Body accept() throws IOException {
            if ("100-continue".equalsIgnoreCase(headers.get("expect"))) {
                out.write("HTTP/1.1 100 Continue\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
                out.flush();
                headers.remove("expect");
            }
            return body;
        }
    }

    private static final class Reply extends Exception {
        final int status;
        final Object json;
        Reply(int status, Object json) {
            this.status = status;
            this.json = json;
        }
        static Reply error(int status, String message) {
            return new Reply(status, Json.map("message", message));
        }
    }

    private final Host host;
    private final ServerSocket socket;
    private final long idleMs;
    private final ThreadPoolExecutor workers = new ThreadPoolExecutor(0, 16, 30, TimeUnit.SECONDS,
            new SynchronousQueue<>());
    private final ScheduledExecutorService reaper = Executors.newSingleThreadScheduledExecutor();
    private final Map<String, long[]> pinFailures = new HashMap<>();
    private Session session;
    private String waitingIp;
    private boolean withdrawn;

    /** The socket may be TLS or plain; the server takes ownership of it. */
    public Server(ServerSocket socket, Host host) {
        this(socket, host, 60_000);
    }

    public Server(ServerSocket socket, Host host, long idleMs) {
        this.socket = socket;
        this.host = host;
        this.idleMs = idleMs;
        Thread acceptor = new Thread(this::acceptLoop, "localsend-accept");
        acceptor.setDaemon(true);
        acceptor.start();
        reaper.scheduleWithFixedDelay(this::expire, 200, 200, TimeUnit.MILLISECONDS);
    }

    public int port() { return socket.getLocalPort(); }

    public synchronized boolean busy() { return session != null || waitingIp != null; }

    @Override public void close() {
        try { socket.close(); } catch (IOException ignored) { }
        reaper.shutdownNow();
        workers.shutdown();
        Session s;
        synchronized (this) { s = session; session = null; }
        end(s, "Receiving was stopped");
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
            try {
                workers.execute(() -> serve(client));
            } catch (RejectedExecutionException e) {
                try { client.close(); } catch (IOException ignored) { }
            }
        }
    }

    private void serve(Socket client) {
        try (Socket c = client) {
            c.setSoTimeout(30_000);
            InputStream in = new BufferedInputStream(c.getInputStream(), 64 * 1024);
            OutputStream out = c.getOutputStream();
            Request request = read(in);
            request.ip = c.getInetAddress().getHostAddress();
            request.out = out;
            Reply reply;
            try {
                reply = route(request);
            } catch (Reply r) {
                reply = r;
            } catch (IllegalArgumentException e) {
                reply = Reply.error(400, "Invalid request");
            } catch (Exception e) {
                reply = Reply.error(500, String.valueOf(e.getMessage()));
            }
            byte[] body = reply.json == null ? new byte[0]
                    : Json.write(reply.json).getBytes(StandardCharsets.UTF_8);
            String head = "HTTP/1.1 " + reply.status + " " + (reply.status < 300 ? "OK" : "Error")
                    + "\r\nContent-Type: application/json\r\nContent-Length: " + body.length
                    + "\r\nConnection: close\r\n\r\n";
            out.write(head.getBytes(StandardCharsets.US_ASCII));
            out.write(body);
            out.flush();
            // Read what is left (within reason) so the reply is not lost to a connection reset.
            if (!request.headers.containsKey("expect")) {
                byte[] skip = new byte[8192];
                long limit = 16 * 1024 * 1024;
                int n;
                while (limit > 0 && (n = request.body.read(skip, 0, skip.length)) > 0) limit -= n;
            }
        } catch (IOException ignored) {
            // The peer went away.
        }
    }

    private static String line(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        int c;
        while ((c = in.read()) != '\n') {
            if (c < 0 || b.size() > 8192) throw new IOException("Bad request");
            if (c != '\r') b.write(c);
        }
        return new String(b.toByteArray(), StandardCharsets.UTF_8);
    }

    private static Request read(InputStream in) throws IOException {
        Request r = new Request();
        String[] first = line(in).split(" ");
        if (first.length != 3) throw new IOException("Bad request");
        r.method = first[0];
        int q = first[1].indexOf('?');
        r.path = q < 0 ? first[1] : first[1].substring(0, q);
        if (q >= 0) {
            for (String pair : first[1].substring(q + 1).split("&")) {
                int eq = pair.indexOf('=');
                if (eq > 0) {
                    try {
                        r.query.put(pair.substring(0, eq), URLDecoder.decode(pair.substring(eq + 1), "UTF-8"));
                    } catch (IllegalArgumentException e) {
                        throw new IOException("Bad query");
                    }
                }
            }
        }
        for (int i = 0; ; i++) {
            String h = line(in);
            if (h.isEmpty()) break;
            if (i > 100) throw new IOException("Too many headers");
            int colon = h.indexOf(':');
            if (colon > 0) {
                r.headers.put(h.substring(0, colon).trim().toLowerCase(Locale.ROOT), h.substring(colon + 1).trim());
            }
        }
        if ("chunked".equalsIgnoreCase(r.headers.get("transfer-encoding"))) {
            r.body = new Body(in, 0, true);
        } else {
            long length = 0;
            try {
                if (r.headers.containsKey("content-length")) length = Long.parseLong(r.headers.get("content-length"));
            } catch (NumberFormatException e) {
                throw new IOException("Bad length");
            }
            r.body = new Body(in, length, false);
        }
        return r;
    }

    /** A request body, either of known length or chunked. Truncation is an error. */
    private static final class Body {
        private final InputStream in;
        private final boolean chunked;
        private long left;
        private boolean first = true;
        private boolean done;

        Body(InputStream in, long length, boolean chunked) {
            this.in = in;
            this.left = length;
            this.chunked = chunked;
        }

        int read(byte[] b, int off, int len) throws IOException {
            if (done) return -1;
            if (left == 0) {
                if (!chunked) return -1;
                if (!first && !line(in).isEmpty()) throw new IOException("Bad chunk");
                first = false;
                String size = line(in);
                int semi = size.indexOf(';');
                try {
                    left = Long.parseLong((semi < 0 ? size : size.substring(0, semi)).trim(), 16);
                } catch (NumberFormatException e) {
                    throw new IOException("Bad chunk");
                }
                if (left < 0) throw new IOException("Bad chunk");
                if (left == 0) {
                    while (!line(in).isEmpty()) { /* trailers */ }
                    done = true;
                    return -1;
                }
            }
            int n = in.read(b, off, (int) Math.min(len, left));
            if (n < 0) throw new IOException("Connection closed early");
            left -= n;
            return n;
        }
    }

    private static Map<String, Object> json(Request r) throws IOException {
        Body body = r.accept();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int n;
        while ((n = body.read(buffer, 0, buffer.length)) != -1) {
            if (out.size() + n > MAX_JSON) throw new IOException("Request too large");
            out.write(buffer, 0, n);
        }
        return Json.object(Json.parse(new String(out.toByteArray(), StandardCharsets.UTF_8)));
    }

    private Reply route(Request r) throws Exception {
        String prefix = "/api/localsend/v2/";
        if (!r.path.startsWith(prefix)) throw Reply.error(404, "Not found");
        String action = r.path.substring(prefix.length());
        if (action.equals("info") && r.method.equals("GET")) return new Reply(200, host.self().toMap());
        if (!r.method.equals("POST")) throw Reply.error(404, "Not found");
        switch (action) {
            case "register": {
                Device peer = Device.from(json(r), r.ip, Device.PORT, "https");
                if (!peer.fingerprint.equals(host.self().fingerprint)) host.seen(peer);
                return new Reply(200, host.self().toMap());
            }
            case "prepare-upload": return prepare(r);
            case "upload": return upload(r);
            case "cancel": return cancel(r);
            default: throw Reply.error(404, "Not found");
        }
    }

    private synchronized void checkPin(Request r) throws Reply {
        String pin = host.pin();
        if (pin == null || pin.isEmpty()) return;
        long[] failures = pinFailures.computeIfAbsent(r.ip, k -> new long[2]);
        long now = System.currentTimeMillis();
        if (now - failures[1] > PIN_LOCK_MS) failures[0] = 0;
        if (failures[0] >= 3) throw Reply.error(429, "Too many attempts");
        String given = r.query.get("pin");
        if (given != null && MessageDigest.isEqual(given.getBytes(StandardCharsets.UTF_8),
                pin.getBytes(StandardCharsets.UTF_8))) {
            pinFailures.remove(r.ip);
            return;
        }
        if (given != null && !given.isEmpty()) {
            failures[0]++;
            failures[1] = now;
        }
        throw Reply.error(401, "PIN required");
    }

    private Reply prepare(Request r) throws Exception {
        checkPin(r);
        Map<String, Object> body = json(r);
        Device sender = Device.from(Json.object(body.get("info")), r.ip, Device.PORT, "https");
        Map<String, Item> files = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : Json.object(body.get("files")).entrySet()) {
            files.put(e.getKey(), Item.from(e.getKey(), Json.object(e.getValue())));
        }
        if (files.isEmpty()) throw Reply.error(400, "No files");
        Item only = files.size() == 1 ? files.values().iterator().next() : null;
        if (only != null && only.isMessage()) {
            synchronized (this) {
                if (busy()) throw Reply.error(409, "Blocked by another session");
            }
            if (!host.message(sender, only.preview)) throw Reply.error(403, "Rejected");
            // The message came with the offer, so there is nothing left to transfer.
            return new Reply(204, null);
        }
        synchronized (this) {
            if (busy()) throw Reply.error(409, "Blocked by another session");
            waitingIp = r.ip;
            withdrawn = false;
        }
        Approval approval = null;
        Session s = null;
        try {
            approval = host.approve(sender, files);
        } finally {
            synchronized (this) {
                waitingIp = null;
                if (approval != null && !withdrawn && !socket.isClosed()) {
                    s = new Session();
                    s.ip = r.ip;
                    s.approval = approval;
                    s.touched = System.currentTimeMillis();
                    for (Item item : files.values()) {
                        if (!approval.wants(item)) continue;
                        s.pending.put(item.id, item);
                        s.tokens.put(item.id, UUID.randomUUID().toString());
                    }
                    if (!s.pending.isEmpty()) session = s;
                }
            }
        }
        if (s == null || s.pending.isEmpty()) {
            if (approval != null) approval.finished(0, s == null ? "Cancelled by sender" : "Nothing accepted");
            throw Reply.error(403, "Rejected");
        }
        long total = 0;
        for (Item item : s.pending.values()) total += item.size;
        approval.progress().setTotal(total);
        return new Reply(200, Json.map("sessionId", s.id, "files", s.tokens));
    }

    private Reply upload(Request r) throws Exception {
        String sessionId = r.query.get("sessionId");
        String fileId = r.query.get("fileId");
        String token = r.query.get("token");
        if (sessionId == null || fileId == null || token == null) throw Reply.error(400, "Missing parameters");
        Session s;
        Item item;
        synchronized (this) {
            s = session;
            if (s == null || !s.id.equals(sessionId) || !s.ip.equals(r.ip)
                    || !token.equals(s.tokens.get(fileId))) {
                throw Reply.error(403, "Invalid token or IP address");
            }
            item = s.pending.get(fileId);
            if (item == null || !s.active.add(fileId)) throw Reply.error(409, "Already received");
        }
        Output output = null;
        boolean committed = false;
        String problem = null;
        try {
            Progress progress = s.approval.progress();
            progress.check();
            output = s.approval.open(item);
            if (output == null) { // Skipped by the user's conflict choice.
                committed = true;
                progress.add(item.size);
                byte[] skip = new byte[64 * 1024];
                Body body = r.accept();
                while (body.read(skip, 0, skip.length) != -1) progress.check();
                return new Reply(200, null);
            }
            progress.setCurrent(item.name);
            MessageDigest digest = item.sha256 == null ? null : sha256();
            Body body = r.accept();
            byte[] buffer = new byte[128 * 1024];
            long total = 0;
            int n;
            while ((n = body.read(buffer, 0, buffer.length)) != -1) {
                progress.check();
                total += n;
                if (total > item.size) throw new IOException("More data than announced");
                output.write(buffer, 0, n);
                if (digest != null) digest.update(buffer, 0, n);
                progress.add(n);
                synchronized (this) { s.touched = System.currentTimeMillis(); }
            }
            if (total != item.size) throw new IOException("File arrived incomplete");
            if (digest != null && !Identity.hex(digest.digest()).equalsIgnoreCase(item.sha256)) {
                problem = item.name + ": checksum mismatch";
                throw Reply.error(422, "Checksum mismatch");
            }
            synchronized (this) {
                if (session != s) throw new IOException("Session ended");
            }
            output.commit();
            committed = true;
            synchronized (this) { s.received++; }
            return new Reply(200, null);
        } catch (IOException e) {
            problem = item.name + ": " + e.getMessage();
            throw e;
        } finally {
            if (!committed && output != null) output.abort();
            boolean over = false;
            synchronized (this) {
                s.active.remove(fileId);
                s.pending.remove(fileId);
                s.touched = System.currentTimeMillis();
                if (!committed) s.problem = problem == null ? "A file failed" : problem;
                if (session == s && s.pending.isEmpty()) {
                    session = null;
                    over = true;
                }
            }
            if (over) end(s, s.problem);
        }
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private Reply cancel(Request r) {
        String id = r.query.get("sessionId");
        Session ended = null;
        boolean withdraw = false;
        synchronized (this) {
            if (waitingIp != null && waitingIp.equals(r.ip)) {
                withdrawn = true;
                withdraw = true;
            } else if (session != null && session.ip.equals(r.ip) && session.id.equals(id)) {
                ended = session;
                session = null;
            }
        }
        if (withdraw) host.withdrawn();
        if (ended != null) {
            ended.approval.progress().cancel();
            end(ended, "Cancelled by sender");
        }
        return new Reply(200, null);
    }

    /** Ends sessions that were cancelled here or abandoned by the sender. */
    private void expire() {
        Session ended = null;
        String why = null;
        synchronized (this) {
            if (session != null) {
                if (session.approval.progress().isCancelled()) {
                    why = "Cancelled";
                } else if (session.active.isEmpty()
                        && System.currentTimeMillis() - session.touched > idleMs) {
                    why = "The sender stopped sending";
                }
                if (why != null) {
                    ended = session;
                    session = null;
                }
            }
        }
        end(ended, why);
    }

    private static void end(Session s, String problem) {
        if (s != null) s.approval.finished(s.received, problem);
    }
}
