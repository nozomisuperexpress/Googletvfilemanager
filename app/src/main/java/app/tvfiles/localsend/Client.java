package app.tvfiles.localsend;

import app.tvfiles.core.Json;
import app.tvfiles.core.Progress;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.X509TrustManager;

/** The sending side of LocalSend protocol v2. */
public final class Client {
    public static final class PinRequired extends IOException {
        PinRequired() { super("PIN required"); }
    }

    public static final class Offer {
        public final String sessionId;
        /** Tokens for the files the receiver wants. */
        public final Map<String, String> tokens = new LinkedHashMap<>();
        Offer(String sessionId) { this.sessionId = sessionId; }
    }

    private final Identity identity;

    public Client(Identity identity) {
        this.identity = identity;
    }

    /**
     * LocalSend certificates are self-signed, so trust means "the certificate whose hash the
     * device announced". With no announced hash (manual address) it records what it sees.
     */
    private static final class Pin implements X509TrustManager {
        final String expected;
        String seen;
        Pin(String expected) { this.expected = expected; }

        @Override public void checkServerTrusted(X509Certificate[] chain, String type) throws CertificateException {
            if (chain == null || chain.length == 0) throw new CertificateException("No certificate");
            seen = Identity.hash(chain[0].getEncoded());
            if (expected != null && !expected.isEmpty() && !expected.equalsIgnoreCase(seen)) {
                throw new CertificateException("The device's certificate does not match");
            }
        }

        @Override public void checkClientTrusted(X509Certificate[] chain, String type) throws CertificateException {
            throw new CertificateException("Not a server");
        }

        @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
    }

    private HttpURLConnection open(String protocol, String ip, int port, String path, Pin pin) throws IOException {
        String address = ip.indexOf(':') >= 0 ? "[" + ip + "]" : ip;
        URL url = new URL(protocol, address, port, "/api/localsend/v2/" + path);
        HttpURLConnection c = (HttpURLConnection) url.openConnection(Proxy.NO_PROXY);
        if (c instanceof HttpsURLConnection) {
            try {
                ((HttpsURLConnection) c).setSSLSocketFactory(identity.context(pin).getSocketFactory());
            } catch (GeneralSecurityException e) {
                throw new IOException(e.getMessage(), e);
            }
            // Identity is checked by certificate hash, not by host name.
            ((HttpsURLConnection) c).setHostnameVerifier((host, session) -> true);
        }
        c.setConnectTimeout(5000);
        c.setReadTimeout(30000);
        c.setInstanceFollowRedirects(false);
        c.setUseCaches(false);
        return c;
    }

    private static void post(HttpURLConnection c, Object json) throws IOException {
        byte[] body = Json.write(json).getBytes(StandardCharsets.UTF_8);
        c.setRequestMethod("POST");
        c.setDoOutput(true);
        c.setRequestProperty("Content-Type", "application/json");
        c.setFixedLengthStreamingMode(body.length);
        try (OutputStream out = c.getOutputStream()) {
            out.write(body);
        }
    }

    private static Map<String, Object> response(HttpURLConnection c) throws IOException {
        try (InputStream in = c.getInputStream()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int n;
            while ((n = in.read(buffer)) != -1) {
                if (out.size() > 8 * 1024 * 1024) throw new IOException("Reply too large");
                out.write(buffer, 0, n);
            }
            return Json.object(Json.parse(new String(out.toByteArray(), StandardCharsets.UTF_8)));
        } catch (IllegalArgumentException e) {
            throw new IOException("Unreadable reply from the device", e);
        }
    }

    private static IOException failure(int status) {
        switch (status) {
            case 403: return new IOException("The device declined");
            case 409: return new IOException("The device is busy with another transfer");
            case 422: return new IOException("The file arrived damaged");
            case 429: return new IOException("Too many attempts. Try again later");
            default: return new IOException("The device reported error " + status);
        }
    }

    /** Introduces ourselves; also used to look up a manually entered address. */
    public Device register(Device peer, Device self) throws IOException {
        Pin pin = new Pin(peer.fingerprint);
        HttpURLConnection c = open(peer.protocol, peer.ip, peer.port, "register", pin);
        try {
            post(c, self.toMap());
            if (c.getResponseCode() != 200) throw failure(c.getResponseCode());
            Map<String, Object> m = response(c);
            Device d = Device.from(m, peer.ip, peer.port, peer.protocol);
            String fingerprint = pin.seen != null ? pin.seen : d.fingerprint;
            return new Device(d.alias, fingerprint, peer.ip, peer.port, peer.protocol, d.type);
        } finally {
            c.disconnect();
        }
    }

    public Device find(String ip, int port, Device self) throws IOException {
        try {
            return register(new Device("", "", ip, port, "https"), self);
        } catch (IOException secure) {
            try {
                return register(new Device("", "", ip, port, "http"), self);
            } catch (IOException plain) {
                throw secure;
            }
        }
    }

    /** Asks the receiver to accept files. This waits while a person decides. */
    public Offer offer(Device peer, Device self, List<Item> files, String pin, Progress progress) throws IOException {
        String path = "prepare-upload";
        if (pin != null) path += "?pin=" + URLEncoder.encode(pin, "UTF-8");
        HttpURLConnection c = open(peer.protocol, peer.ip, peer.port, path, new Pin(peer.fingerprint));
        c.setReadTimeout(120_000);
        Map<String, Object> list = new LinkedHashMap<>();
        for (Item f : files) list.put(f.id, f.toMap());
        ScheduledExecutorService watcher = Executors.newSingleThreadScheduledExecutor();
        watcher.scheduleWithFixedDelay(() -> {
            if (progress.isCancelled()) {
                cancel(peer, null);
                c.disconnect();
                watcher.shutdown();
            }
        }, 200, 200, TimeUnit.MILLISECONDS);
        try {
            post(c, Json.map("info", self.toMap(), "files", list));
            int status = c.getResponseCode();
            if (status == 204) return new Offer("");
            if (status == 401) throw new PinRequired();
            if (status != 200) throw failure(status);
            Map<String, Object> m = response(c);
            Offer offer = new Offer(Json.string(m, "sessionId", ""));
            Object tokens = m.get("files");
            if (tokens instanceof Map) {
                for (Map.Entry<String, Object> e : Json.object(tokens).entrySet()) {
                    offer.tokens.put(e.getKey(), String.valueOf(e.getValue()));
                }
            }
            progress.check();
            return offer;
        } catch (IOException e) {
            progress.check();
            throw e;
        } finally {
            watcher.shutdownNow();
            c.disconnect();
        }
    }

    public void upload(Device peer, Offer offer, Item file, InputStream in, Progress progress) throws IOException {
        String path = "upload?sessionId=" + URLEncoder.encode(offer.sessionId, "UTF-8")
                + "&fileId=" + URLEncoder.encode(file.id, "UTF-8")
                + "&token=" + URLEncoder.encode(offer.tokens.get(file.id), "UTF-8");
        HttpURLConnection c = open(peer.protocol, peer.ip, peer.port, path, new Pin(peer.fingerprint));
        try {
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/octet-stream");
            c.setFixedLengthStreamingMode(file.size);
            try (OutputStream out = c.getOutputStream()) {
                byte[] buffer = new byte[128 * 1024];
                long left = file.size;
                while (left > 0) {
                    progress.check();
                    int n = in.read(buffer, 0, (int) Math.min(left, buffer.length));
                    if (n < 0) throw new IOException("The file changed while sending: " + file.name);
                    out.write(buffer, 0, n);
                    left -= n;
                    progress.add(n);
                }
            }
            int status = c.getResponseCode();
            if (status != 200 && status != 204) throw failure(status);
        } finally {
            c.disconnect();
        }
    }

    public void cancel(Device peer, String sessionId) {
        try {
            String path = sessionId == null ? "cancel"
                    : "cancel?sessionId=" + URLEncoder.encode(sessionId, "UTF-8");
            HttpURLConnection c = open(peer.protocol, peer.ip, peer.port, path, new Pin(peer.fingerprint));
            c.setReadTimeout(5000);
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setFixedLengthStreamingMode(0);
            c.getOutputStream().close();
            c.getResponseCode();
            c.disconnect();
        } catch (IOException ignored) {
            // Best effort: the receiver also times the session out.
        }
    }
}
