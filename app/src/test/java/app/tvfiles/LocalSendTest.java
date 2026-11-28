package app.tvfiles;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import app.tvfiles.core.Progress;
import app.tvfiles.localsend.Client;
import app.tvfiles.localsend.Device;
import app.tvfiles.localsend.Identity;
import app.tvfiles.localsend.Item;
import app.tvfiles.localsend.Server;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.Test;

public class LocalSendTest {

    private static class Host implements Server.Host {
        final Identity identity;
        String pin = "";
        boolean accept = true;
        final Map<String, byte[]> files = new HashMap<>();
        final LinkedBlockingQueue<String> finished = new LinkedBlockingQueue<>();
        final Progress progress = new Progress();

        Host(Identity identity) { this.identity = identity; }

        @Override public Device self() {
            return new Device("receiver", identity.fingerprint, "", 1, "https");
        }
        @Override public String pin() { return pin; }
        @Override public void seen(Device peer) { }
        @Override public void withdrawn() { }

        @Override public Server.Approval approve(Device sender, Map<String, Item> offered) {
            if (!accept) return null;
            return new Server.Approval() {
                @Override public Server.Output open(Item file) {
                    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                    return new Server.Output() {
                        @Override public void write(byte[] b, int off, int len) { bytes.write(b, off, len); }
                        @Override public void commit() { files.put(file.name, bytes.toByteArray()); }
                        @Override public void abort() { }
                    };
                }
                @Override public Progress progress() { return progress; }
                @Override public void finished(int received, String problem) {
                    finished.add(received + "|" + problem);
                }
            };
        }
    }

    private static Server server(Host host) throws Exception {
        return new Server(host.identity.context(null).getServerSocketFactory().createServerSocket(0), host);
    }

    @Test public void certificateIsValidAndReloads() throws Exception {
        Identity id = Identity.create();
        X509Certificate cert = (X509Certificate) CertificateFactory.getInstance("X.509")
                .generateCertificate(new ByteArrayInputStream(id.certificate));
        cert.checkValidity();
        cert.verify(cert.getPublicKey());
        assertEquals(3, cert.getVersion());
        assertEquals(id.fingerprint, Identity.load(id.privateKey, id.certificate).fingerprint);
    }

    @Test public void sendsFilesAndFoldersOverTls() throws Exception {
        Identity a = Identity.create(), b = Identity.create();
        Host host = new Host(b);
        try (Server server = server(host)) {
            Client client = new Client(a);
            Device self = new Device("sender", a.fingerprint, "", 1, "https");
            Device peer = client.find("127.0.0.1", server.port(), self);
            assertEquals(b.fingerprint, peer.fingerprint);
            assertEquals("receiver", peer.alias);

            byte[] big = new byte[3_000_000];
            new Random(1).nextBytes(big);
            List<Item> items = Arrays.asList(
                    new Item("1", "folder/sub/big.bin", big.length, 1_700_000_000_000L, null),
                    new Item("2", "empty.txt", 0, 0, null));
            Client.Offer offer = client.offer(peer, self, items, null, new Progress());
            client.upload(peer, offer, items.get(0), new ByteArrayInputStream(big), new Progress());
            client.upload(peer, offer, items.get(1), new ByteArrayInputStream(new byte[0]), new Progress());
            assertEquals("2|null", host.finished.poll(5, TimeUnit.SECONDS));
            assertArrayEquals(big, host.files.get("folder/sub/big.bin"));
            assertEquals(0, host.files.get("empty.txt").length);
        }
    }

    @Test public void pinDeclineBusyAndWrongCertificate() throws Exception {
        Identity a = Identity.create(), b = Identity.create();
        Host host = new Host(b);
        host.pin = "4321";
        try (Server server = server(host)) {
            Client client = new Client(a);
            Device self = new Device("sender", a.fingerprint, "", 1, "https");
            Device peer = new Device("r", b.fingerprint, "127.0.0.1", server.port(), "https");
            List<Item> items = Arrays.asList(new Item("1", "a", 1, 0, null));
            try {
                client.offer(peer, self, items, null, new Progress());
                fail();
            } catch (Client.PinRequired expected) { }
            host.accept = false;
            try {
                client.offer(peer, self, items, "4321", new Progress());
                fail();
            } catch (IOException e) {
                assertTrue(e.getMessage(), e.getMessage().contains("declined"));
            }
            host.accept = true;
            Client.Offer offer = client.offer(peer, self, items, "4321", new Progress());
            try {
                client.offer(peer, self, items, "4321", new Progress());
                fail();
            } catch (IOException e) {
                assertTrue(e.getMessage(), e.getMessage().contains("busy"));
            }
            client.cancel(peer, offer.sessionId);
            assertEquals("0|Cancelled by sender", host.finished.poll(5, TimeUnit.SECONDS));

            for (int i = 0; i < 3; i++) {
                try {
                    client.offer(peer, self, items, "0000", new Progress());
                    fail();
                } catch (IOException expected) { }
            }
            try {
                client.offer(peer, self, items, "4321", new Progress());
                fail();
            } catch (IOException e) {
                assertTrue(e.getMessage(), e.getMessage().contains("Too many"));
            }

            Device impostor = new Device("r", a.fingerprint, "127.0.0.1", server.port(), "https");
            try {
                client.register(impostor, self);
                fail();
            } catch (IOException expected) { }
        }
    }

    private static String raw(int port, String request) throws IOException {
        try (Socket s = new Socket("127.0.0.1", port)) {
            OutputStream out = s.getOutputStream();
            out.write(request.getBytes(StandardCharsets.UTF_8));
            out.flush();
            InputStream in = s.getInputStream();
            ByteArrayOutputStream reply = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int n;
            while ((n = in.read(buffer)) != -1) reply.write(buffer, 0, n);
            return new String(reply.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static String post(int port, String path, String body) throws IOException {
        return raw(port, "POST /api/localsend/v2/" + path + " HTTP/1.1\r\nContent-Length: "
                + body.length() + "\r\n\r\n" + body);
    }

    private static String between(String text, String before) {
        int start = text.indexOf(before) + before.length();
        return text.substring(start, text.indexOf('"', start));
    }

    @Test public void acceptsChunkedUploadsAndRejectsBadOnes() throws Exception {
        Host host = new Host(Identity.create());
        try (Server server = new Server(new ServerSocket(0), host)) {
            int port = server.port();
            String offer = "{\"info\":{\"alias\":\"s\",\"fingerprint\":\"x\"},\"files\":{"
                    + "\"a\":{\"id\":\"a\",\"fileName\":\"a.txt\",\"size\":5},"
                    + "\"b\":{\"id\":\"b\",\"fileName\":\"b.txt\",\"size\":5}}}";
            String reply = post(port, "prepare-upload", offer);
            assertTrue(reply, reply.startsWith("HTTP/1.1 200"));
            String session = between(reply, "\"sessionId\":\"");
            String a = between(reply, "\"a\":\"");
            String b = between(reply, "\"b\":\"");

            assertTrue(post(port, "upload?sessionId=" + session + "&fileId=a&token=bad", "hello")
                    .startsWith("HTTP/1.1 403"));
            String chunked = raw(port, "POST /api/localsend/v2/upload?sessionId=" + session
                    + "&fileId=a&token=" + a + " HTTP/1.1\r\nTransfer-Encoding: chunked\r\n"
                    + "Expect: 100-continue\r\n\r\n3\r\nhel\r\n2\r\nlo\r\n0\r\n\r\n");
            assertTrue(chunked, chunked.contains("100 Continue") && chunked.contains("200 OK"));
            assertEquals("hello", new String(host.files.get("a.txt"), StandardCharsets.UTF_8));

            String tooLong = post(port, "upload?sessionId=" + session + "&fileId=b&token=" + b, "toolong");
            assertTrue(tooLong, tooLong.startsWith("HTTP/1.1 500"));
            assertTrue(!host.files.containsKey("b.txt"));
            String end = host.finished.poll(5, TimeUnit.SECONDS);
            assertTrue(end, end.startsWith("1|b.txt"));
            assertTrue(post(port, "prepare-upload", "nonsense").startsWith("HTTP/1.1 400"));
        }
    }

    @Test public void abandonedSessionExpires() throws Exception {
        Host host = new Host(Identity.create());
        try (Server server = new Server(new ServerSocket(0), host, 300)) {
            post(server.port(), "prepare-upload",
                    "{\"info\":{},\"files\":{\"a\":{\"fileName\":\"a\",\"size\":1}}}");
            String end = host.finished.poll(5, TimeUnit.SECONDS);
            assertEquals("0|The sender stopped sending", end);
        }
    }

    @Test public void acceptsOnlyTheChosenFiles() throws Exception {
        Identity a = Identity.create(), b = Identity.create();
        Map<String, byte[]> got = new HashMap<>();
        LinkedBlockingQueue<Integer> ended = new LinkedBlockingQueue<>();
        Progress counted = new Progress();
        Host host = new Host(b) {
            @Override public Server.Approval approve(Device sender, Map<String, Item> offered) {
                return new Server.Approval() {
                    @Override public boolean wants(Item file) { return !file.name.equals("no"); }
                    @Override public Server.Output open(Item file) {
                        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                        return new Server.Output() {
                            @Override public void write(byte[] x, int off, int len) { bytes.write(x, off, len); }
                            @Override public void commit() { got.put(file.name, bytes.toByteArray()); }
                            @Override public void abort() { }
                        };
                    }
                    @Override public Progress progress() { return counted; }
                    @Override public void finished(int received, String problem) { ended.add(received); }
                };
            }
        };
        try (Server server = server(host)) {
            Client client = new Client(a);
            Device self = new Device("sender", a.fingerprint, "", 1, "https");
            Device peer = new Device("r", b.fingerprint, "127.0.0.1", server.port(), "https");
            Item yes = new Item("1", "yes", 2, 0, null), no = new Item("2", "no", 2, 0, null);
            Client.Offer offer = client.offer(peer, self, Arrays.asList(yes, no), null, new Progress());
            assertEquals(1, offer.tokens.size());
            assertEquals(2, counted.totalBytes());
            client.upload(peer, offer, yes, new ByteArrayInputStream(new byte[] {1, 2}), new Progress());
            assertEquals(Integer.valueOf(1), ended.poll(5, TimeUnit.SECONDS));
            assertEquals(1, got.size());
        }
    }

    @Test public void deliversTextMessages() throws Exception {
        Identity a = Identity.create(), b = Identity.create();
        LinkedBlockingQueue<String> messages = new LinkedBlockingQueue<>();
        boolean[] allow = {true};
        Host host = new Host(b) {
            @Override public boolean message(Device sender, String text) {
                if (allow[0]) messages.add(sender.alias + ": " + text);
                return allow[0];
            }
        };
        try (Server server = server(host)) {
            Client client = new Client(a);
            Device self = new Device("sender", a.fingerprint, "", 1, "https");
            Device peer = new Device("r", b.fingerprint, "127.0.0.1", server.port(), "https");
            Item text = Item.message("m1", "h\u00e9llo");
            Client.Offer offer = client.offer(peer, self, Arrays.asList(text), null, new Progress());
            assertTrue(offer.tokens.isEmpty());
            assertEquals("sender: h\u00e9llo", messages.poll(5, TimeUnit.SECONDS));
            allow[0] = false;
            try {
                client.offer(peer, self, Arrays.asList(text), null, new Progress());
                fail("refused message");
            } catch (IOException expected) {
                // Declined.
            }
            assertTrue(!server.busy());
        }
    }
}
