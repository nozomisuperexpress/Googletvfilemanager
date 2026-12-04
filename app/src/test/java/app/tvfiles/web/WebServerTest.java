package app.tvfiles.web;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import app.tvfiles.core.Json;
import app.tvfiles.core.Progress;
import app.tvfiles.core.Trash;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class WebServerTest {
    @Rule public final TemporaryFolder temp = new TemporaryFolder();

    private File drive, usb, outside;
    private WebServer server;
    private String cookie;
    private long now = 1_000_000;
    private final List<String> jobs = new ArrayList<>();
    private volatile int changes;

    private final class FakeHost implements WebServer.Host {
        @Override public String name() { return "Test TV"; }

        @Override public List<String[]> roots() {
            return Arrays.asList(new String[] {"Internal storage", drive.getPath()},
                    new String[] {"USB", usb.getPath()});
        }

        @Override public byte[] asset(String name) {
            return ("asset " + name).getBytes(StandardCharsets.UTF_8);
        }

        @Override public Progress start(String title, WebServer.Work work) {
            jobs.add(title);
            Progress progress = new Progress();
            try {
                work.run(progress);
            } catch (Exception ignored) {
                // The server records it.
            }
            return progress;
        }

        @Override public String extract(String archive, boolean newFolder, String password, Progress progress)
                throws WebServer.NeedsPassword {
            if (!"secret".equals(password)) throw new WebServer.NeedsPassword();
            return "Extracted " + new File(archive).getName() + " " + newFolder;
        }

        @Override public void changed() { changes++; }
    }

    /** One reply from the server. */
    private static final class Reply {
        int status;
        final Map<String, String> headers = new LinkedHashMap<>();
        byte[] body;
        boolean complete = true;

        String text() { return new String(body, StandardCharsets.UTF_8); }
        Map<String, Object> json() { return Json.object(Json.parse(text())); }
    }

    @Before public void start() throws IOException {
        drive = temp.newFolder("drive").getCanonicalFile();
        usb = temp.newFolder("usb").getCanonicalFile();
        outside = temp.newFolder("outside").getCanonicalFile();
        write(new File(outside, "private.txt"), "keep out");
        server = new WebServer(new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1")),
                new FakeHost(), "123456", () -> now);
    }

    @After public void stop() { server.close(); }

    private static void write(File f, String text) throws IOException {
        f.getParentFile().mkdirs();
        Files.write(f.toPath(), text.getBytes(StandardCharsets.UTF_8));
    }

    private static String read(File f) throws IOException {
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }

    private Reply send(String method, String target, byte[] body, int declared, String... headers)
            throws IOException {
        try (Socket s = new Socket("127.0.0.1", server.port())) {
            s.setSoTimeout(10_000);
            StringBuilder b = new StringBuilder(method).append(' ').append(target).append(" HTTP/1.1\r\n");
            Map<String, String> h = new LinkedHashMap<>();
            h.put("Host", "127.0.0.1:" + server.port());
            if (!method.equals("GET")) h.put("X-TVFiles", "1");
            if (cookie != null) h.put("Cookie", cookie);
            if (body != null) h.put("Content-Length", String.valueOf(declared));
            for (String line : headers) {
                int colon = line.indexOf(':');
                String value = line.substring(colon + 1).trim();
                if (value.isEmpty()) h.remove(line.substring(0, colon));
                else h.put(line.substring(0, colon), value);
            }
            for (Map.Entry<String, String> e : h.entrySet()) {
                b.append(e.getKey()).append(": ").append(e.getValue()).append("\r\n");
            }
            b.append("\r\n");
            OutputStream out = s.getOutputStream();
            out.write(b.toString().getBytes(StandardCharsets.US_ASCII));
            if (body != null) out.write(body);
            out.flush();
            if (body != null && declared > body.length) s.shutdownOutput();
            return parse(readAll(s.getInputStream()));
        }
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int n;
        while ((n = in.read(buffer)) != -1) out.write(buffer, 0, n);
        return out.toByteArray();
    }

    private static Reply parse(byte[] all) {
        String text = new String(all, StandardCharsets.ISO_8859_1);
        int end = text.indexOf("\r\n\r\n");
        Reply r = new Reply();
        String[] lines = text.substring(0, end).split("\r\n");
        r.status = Integer.parseInt(lines[0].split(" ")[1]);
        for (int i = 1; i < lines.length; i++) {
            int colon = lines[i].indexOf(':');
            r.headers.put(lines[i].substring(0, colon).toLowerCase(Locale.ROOT),
                    lines[i].substring(colon + 1).trim());
        }
        byte[] rest = Arrays.copyOfRange(all, end + 4, all.length);
        if (!"chunked".equals(r.headers.get("transfer-encoding"))) {
            r.body = rest;
            return r;
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        String chunks = new String(rest, StandardCharsets.ISO_8859_1);
        int at = 0;
        r.complete = false;
        while (true) {
            int nl = chunks.indexOf("\r\n", at);
            if (nl < 0) break;
            int size = Integer.parseInt(chunks.substring(at, nl), 16);
            if (size == 0) {
                r.complete = true;
                break;
            }
            out.write(rest, nl + 2, size);
            at = nl + 2 + size + 2;
        }
        r.body = out.toByteArray();
        return r;
    }

    private Reply get(String target, String... headers) throws IOException {
        return send("GET", target, null, 0, headers);
    }

    private Reply post(String target, Object json, String... headers) throws IOException {
        byte[] body = Json.write(json).getBytes(StandardCharsets.UTF_8);
        return send("POST", target, body, body.length, headers);
    }

    private static String q(Object o) throws IOException {
        return URLEncoder.encode(String.valueOf(o), "UTF-8");
    }

    private Reply upload(File dir, String name, String text, String conflict) throws IOException {
        byte[] body = text.getBytes(StandardCharsets.UTF_8);
        return send("PUT", "/api/upload?dir=" + q(dir) + "&name=" + q(name) + "&conflict=" + conflict
                + "&modified=1500000000000", body, body.length);
    }

    private void signIn() throws IOException {
        Reply r = post("/api/login", Json.map("pin", "123 456"));
        assertEquals(200, r.status);
        String set = r.headers.get("set-cookie");
        assertTrue(set.contains("HttpOnly") && set.contains("SameSite=Strict"));
        cookie = set.substring(0, set.indexOf(';'));
    }

    private static List<String> names(Reply r) {
        List<String> out = new ArrayList<>();
        for (Object o : (List<?>) r.json().get("entries")) out.add((String) Json.object(o).get("name"));
        Collections.sort(out);
        return out;
    }

    @Test public void thePageIsOpenButNothingElseIs() throws IOException {
        Reply page = get("/");
        assertEquals(200, page.status);
        assertEquals("asset index.html", page.text());
        assertTrue(page.headers.get("content-security-policy").contains("default-src 'self'"));
        assertEquals("asset app.js", get("/app.js").text());
        assertEquals("asset app.css", get("/app.css").text());
        assertEquals(false, get("/api/state").json().get("signedIn"));
        assertEquals("Test TV", get("/api/state").json().get("name"));
        for (String target : new String[] {"/api/roots", "/api/list?path=" + q(drive),
                "/api/download?path=" + q(new File(outside, "private.txt")), "/api/zip?path=" + q(drive),
                "/api/task?id=1"}) {
            assertEquals(target, 401, get(target).status);
        }
        assertEquals(401, post("/api/delete", Json.map()).status);
        assertEquals(401, upload(drive, "a", "a", "keep").status);
        assertFalse(new File(drive, "a").exists());
        cookie = "tvfiles=guess";
        assertEquals(401, get("/api/roots").status);
    }

    @Test public void wrongPinsPauseThenCloseSignIn() throws IOException {
        for (int i = 0; i < WebServer.TRIES; i++) {
            assertEquals(403, post("/api/login", Json.map("pin", "000000")).status);
        }
        Reply paused = post("/api/login", Json.map("pin", "123456"));
        assertEquals(429, paused.status);
        assertNull(paused.headers.get("set-cookie"));
        now += WebServer.PAUSE_MS + 1;
        signIn();
        cookie = null;
        for (int i = 0; i < WebServer.TRIES_IN_ALL; i++) {
            now += WebServer.PAUSE_MS + 1;
            assertEquals(403, post("/api/login", Json.map("pin", "000000")).status);
        }
        now += WebServer.PAUSE_MS + 1;
        assertTrue(server.signInClosed());
        assertEquals(429, post("/api/login", Json.map("pin", "123456")).status);
    }

    @Test public void otherWebSitesAreRefused() throws IOException {
        signIn();
        Object folder = Json.map("dir", drive.getPath(), "name", "new");
        assertEquals(403, post("/api/mkdir", folder, "X-TVFiles:").status);
        assertEquals(403, post("/api/mkdir", folder, "Origin: http://evil.example").status);
        assertEquals(403, post("/api/mkdir", folder, "Host: evil.example").status);
        assertEquals(403, get("/api/roots", "Host: tv.evil.example:8080").status);
        assertFalse(new File(drive, "new").exists());
        assertEquals(200, post("/api/mkdir", folder,
                "Origin: http://127.0.0.1:" + server.port()).status);
        assertTrue(new File(drive, "new").isDirectory());
    }

    @Test public void whoCountsAsNearby() throws IOException {
        for (String a : new String[] {"127.0.0.1", "192.168.1.20", "10.0.0.5", "172.16.3.4", "169.254.1.1",
                "100.100.1.1", "::1", "fe80::1", "fd12:3456::1"}) {
            assertTrue(a, WebServer.nearby(InetAddress.getByName(a)));
        }
        for (String a : new String[] {"8.8.8.8", "172.32.0.1", "100.128.0.1", "2001:4860:4860::8888"}) {
            assertFalse(a, WebServer.nearby(InetAddress.getByName(a)));
        }
        assertTrue(WebServer.byAddress("192.168.1.5:8080"));
        assertTrue(WebServer.byAddress("[fe80::1]:8080"));
        assertTrue(WebServer.byAddress("localhost"));
        assertFalse(WebServer.byAddress("192.168.1.5.evil.example"));
        assertFalse(WebServer.byAddress("tv.local"));
        assertFalse(WebServer.byAddress(null));
        assertTrue(WebServer.newPin().matches("\\d{6}"));
    }

    @Test public void listingStaysInsideTheDrives() throws IOException {
        write(new File(drive, "roms/game.sfc"), "rom");
        write(new File(drive, ".hidden"), "h");
        write(new File(drive, Trash.DIR + "/x/data/old"), "old");
        Files.createSymbolicLink(new File(drive, "away").toPath(), outside.toPath());
        signIn();
        Reply roots = get("/api/roots");
        assertEquals(2, ((List<?>) roots.json().get("roots")).size());
        Reply top = get("/api/list?path=" + q(drive));
        assertEquals(Arrays.asList("away", "roms"), names(top));
        assertNull(top.json().get("parent"));
        assertEquals(Arrays.asList(".hidden", "away", "roms"),
                names(get("/api/list?path=" + q(drive) + "&hidden=1")));
        assertEquals(drive.getPath(), get("/api/list?path=" + q(drive + "/roms")).json().get("parent"));
        for (String path : new String[] {outside.getPath(), drive + "/../outside", drive + "/away",
                drive + "/" + Trash.DIR, "/", "/etc", "relative", ""}) {
            assertEquals(path, 403, get("/api/list?path=" + q(path)).status);
        }
        for (String path : new String[] {outside + "/private.txt", drive + "/away/private.txt",
                drive + "/../outside/private.txt", "/etc/hostname", drive + "/" + Trash.DIR + "/x/data/old"}) {
            assertEquals(path, 403, get("/api/download?path=" + q(path)).status);
            assertEquals(path, 403, get("/api/zip?path=" + q(path)).status);
            assertEquals(path, 403, post("/api/delete",
                    Json.map("paths", Arrays.asList(path), "permanent", true)).status);
        }
        assertEquals(403, upload(outside, "a", "a", "keep").status);
        assertEquals(403, upload(drive, "away/a", "a", "keep").status);
        // The link itself leads outside, so it is left alone.
        assertEquals(403, post("/api/delete",
                Json.map("paths", Arrays.asList(drive + "/away"), "permanent", true)).status);
        assertEquals("keep out", read(new File(outside, "private.txt")));
        assertEquals(1, outside.list().length);
    }

    @Test public void uploading() throws IOException {
        signIn();
        Reply r = upload(drive, "bios/psx/scph.bin", "one", "keep");
        assertEquals(200, r.status);
        File file = new File(drive, "bios/psx/scph.bin");
        assertEquals("one", read(file));
        assertEquals(1500000000000L, file.lastModified());
        assertEquals("scph (1).bin", upload(drive, "bios/psx/scph.bin", "two", "keep").json().get("saved"));
        assertNull(upload(drive, "bios/psx/scph.bin", "three", "skip").json().get("saved"));
        assertEquals("one", read(file));
        assertEquals("scph.bin", upload(drive, "bios/psx/scph.bin", "four", "replace").json().get("saved"));
        assertEquals("four", read(file));
        assertEquals(409, upload(drive, "bios/psx", "x", "replace").status);
        assertEquals(409, upload(drive, "bios/psx/scph.bin/inside", "x", "keep").status);
        assertEquals(400, upload(drive, "../escape", "x", "keep").status);
        assertEquals(400, upload(drive, "a/../../escape", "x", "keep").status);
        assertFalse(new File(drive.getParentFile(), "escape").exists());
        assertEquals("ünï & 100%.txt", upload(drive, "ünï & 100%.txt", "", "keep").json().get("saved"));
        assertEquals(0, new File(drive, "ünï & 100%.txt").length());
        assertTrue(changes >= 4);
    }

    @Test public void aCutOffUploadLeavesNothingAndKeepsTheOriginal() throws IOException {
        write(new File(drive, "save.srm"), "original");
        signIn();
        Reply r = send("PUT", "/api/upload?dir=" + q(drive) + "&name=save.srm&conflict=replace",
                "half".getBytes(StandardCharsets.UTF_8), 100);
        assertEquals(500, r.status);
        assertEquals("original", read(new File(drive, "save.srm")));
        assertEquals(Collections.singletonList("save.srm"), Arrays.asList(drive.list()));
        assertEquals(0, server.transfers());
    }

    @Test public void askingWhatIsAlreadyThere() throws IOException {
        write(new File(drive, "roms/a.sfc"), "a");
        signIn();
        Reply r = post("/api/check", Json.map("dir", drive.getPath(),
                "names", Arrays.asList("roms/a.sfc", "roms/b.sfc", "roms", "c")));
        assertEquals(Arrays.asList("roms/a.sfc", "roms"), r.json().get("exists"));
        assertTrue(((Number) r.json().get("free")).longValue() > 0);
        assertEquals(200, post("/api/folders",
                Json.map("dir", drive.getPath(), "names", Arrays.asList("roms", "empty/deeper"))).status);
        assertTrue(new File(drive, "empty/deeper").isDirectory());
        assertEquals(400, post("/api/check", Json.map("dir", drive.getPath(), "names", "a")).status);
        assertEquals(400, send("POST", "/api/check", "{nonsense".getBytes(), 9).status);
    }

    @Test public void downloading() throws IOException {
        write(new File(drive, "a \"b\" é.txt"), "0123456789");
        write(new File(drive, "pic.PNG"), "png");
        write(new File(drive, "page.html"), "<script></script>");
        signIn();
        Reply whole = get("/api/download?path=" + q(drive + "/a \"b\" é.txt"));
        assertEquals("0123456789", whole.text());
        assertEquals("10", whole.headers.get("content-length"));
        assertEquals("attachment; filename=\"a _b_ _.txt\"; filename*=UTF-8''a%20%22b%22%20%C3%A9.txt",
                whole.headers.get("content-disposition"));
        Reply part = get("/api/download?path=" + q(drive + "/a \"b\" é.txt"), "Range: bytes=2-5");
        assertEquals(206, part.status);
        assertEquals("2345", part.text());
        assertEquals("bytes 2-5/10", part.headers.get("content-range"));
        assertEquals("789", get("/api/download?path=" + q(drive + "/a \"b\" é.txt"), "Range: bytes=7-").text());
        Reply picture = get("/api/download?inline=1&path=" + q(drive + "/pic.PNG"));
        assertEquals("image/png", picture.headers.get("content-type"));
        assertNull(picture.headers.get("content-disposition"));
        // Anything that could run in the browser is only ever saved.
        Reply page = get("/api/download?inline=1&path=" + q(drive + "/page.html"));
        assertEquals("application/octet-stream", page.headers.get("content-type"));
        assertNotNull(page.headers.get("content-disposition"));
        new File(drive, "folder").mkdir();
        assertEquals(400, get("/api/download?path=" + q(drive + "/folder")).status);
        assertEquals(403, get("/api/download?path=" + q(drive)).status);
        assertEquals(404, get("/api/download?path=" + q(drive + "/gone")).status);
    }

    @Test public void downloadingAsZip() throws IOException {
        write(new File(drive, "set/one.rom"), "1111");
        write(new File(drive, "set/sub/two.rom"), "22");
        new File(drive, "set/empty").mkdirs();
        write(new File(usb, "set"), "same name");
        Files.createSymbolicLink(new File(drive, "set/away").toPath(), outside.toPath());
        signIn();
        Reply r = get("/api/zip?path=" + q(drive + "/set") + "&path=" + q(usb + "/set"));
        assertEquals(200, r.status);
        assertTrue(r.complete);
        assertTrue(r.headers.get("content-disposition").contains("TV%20files.zip"));
        Map<String, String> found = new java.util.TreeMap<>();
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(r.body))) {
            ZipEntry e;
            while ((e = zip.getNextEntry()) != null) {
                found.put(e.getName(), new String(readAll(zip), StandardCharsets.UTF_8));
            }
        }
        assertEquals("{set (1)=same name, set/=, set/empty/=, set/one.rom=1111, set/sub/=, set/sub/two.rom=22}",
                found.toString());
        assertTrue(get("/api/zip?path=" + q(drive + "/set")).headers.get("content-disposition")
                .contains("set.zip"));
    }

    @Test public void manyItemsCanBeDownloadedAtOnce() throws IOException {
        StringBuilder target = new StringBuilder("/api/zip?");
        for (int i = 0; i < 400; i++) {
            File f = new File(drive, "a rather long game name number " + i + ".rom");
            write(f, "x");
            target.append("&path=").append(q(f));
        }
        assertTrue(target.length() > 20_000);
        signIn();
        assertTrue(get(target.toString()).complete);
    }

    private Map<String, Object> finished(Reply r) throws IOException {
        assertEquals(r.text(), 200, r.status);
        Map<String, Object> t = get("/api/task?id=" + r.json().get("task")).json();
        assertEquals(true, t.get("finished"));
        return t;
    }

    @Test public void changingThings() throws IOException {
        write(new File(drive, "a/file"), "f");
        write(new File(drive, "b/file"), "old");
        signIn();
        assertEquals(409, post("/api/mkdir", Json.map("dir", drive.getPath(), "name", "a")).status);
        assertEquals(400, post("/api/mkdir", Json.map("dir", drive.getPath(), "name", "x/y")).status);
        assertEquals(400, post("/api/mkdir", Json.map("dir", drive.getPath(), "name", Trash.DIR)).status);
        assertEquals(200, post("/api/rename", Json.map("path", drive + "/a/file", "name", "renamed")).status);
        assertEquals("f", read(new File(drive, "a/renamed")));
        assertEquals(400, post("/api/rename", Json.map("path", drive + "/a", "name", "..")).status);
        assertEquals(403, post("/api/rename", Json.map("path", drive.getPath(), "name", "z")).status);

        write(new File(drive, "a/file"), "new");
        Map<String, Object> copy = finished(post("/api/transfer", Json.map("paths",
                Arrays.asList(drive + "/a/file"), "to", drive + "/b", "move", false, "conflict", "keep")));
        assertNull(copy.get("error"));
        assertEquals("new", read(new File(drive, "b/file (1)")));
        assertEquals("old", read(new File(drive, "b/file")));
        finished(post("/api/transfer", Json.map("paths", Arrays.asList(drive + "/a/file"),
                "to", drive + "/b", "move", true, "conflict", "replace")));
        assertEquals("new", read(new File(drive, "b/file")));
        assertFalse(new File(drive, "a/file").exists());
        Map<String, Object> across = finished(post("/api/transfer", Json.map("paths",
                Arrays.asList(drive + "/b"), "to", usb.getPath(), "move", true, "conflict", "keep")));
        assertNull(across.get("error"));
        assertEquals("new", read(new File(usb, "b/file")));
        assertFalse(new File(drive, "b").exists());
        Map<String, Object> into = finished(post("/api/transfer", Json.map("paths",
                Arrays.asList(usb + "/b"), "to", usb + "/b", "move", true)));
        assertNotNull(into.get("error"));

        finished(post("/api/delete", Json.map("paths", Arrays.asList(usb + "/b"), "permanent", false)));
        assertFalse(new File(usb, "b").exists());
        assertEquals(usb + "/b", Trash.list(usb.getPath()).get(0).originalPath);
        finished(post("/api/delete", Json.map("paths", Arrays.asList(drive + "/a"), "permanent", true)));
        assertFalse(new File(drive, "a").exists());
        assertEquals(403, post("/api/delete",
                Json.map("paths", Arrays.asList(usb.getPath()), "permanent", true)).status);
        // One bad path stops the whole request before anything is touched.
        write(new File(drive, "stays"), "s");
        assertEquals(403, post("/api/delete", Json.map("paths",
                Arrays.asList(drive + "/stays", outside + "/private.txt"), "permanent", true)).status);
        assertTrue(new File(drive, "stays").exists());
        assertEquals(400, post("/api/delete", Json.map("paths", new ArrayList<>())).status);
        assertTrue(jobs.get(0).startsWith("Copy file"));
    }

    @Test public void extractingAsksForPasswords() throws IOException {
        write(new File(drive, "games.zip"), "zip");
        signIn();
        Map<String, Object> first = finished(post("/api/extract",
                Json.map("path", drive + "/games.zip", "newFolder", true)));
        assertEquals(true, first.get("needsPassword"));
        assertNull(first.get("error"));
        Map<String, Object> second = finished(post("/api/extract",
                Json.map("path", drive + "/games.zip", "newFolder", false, "password", "secret")));
        assertEquals(false, second.get("needsPassword"));
        assertEquals("Extracted games.zip false", second.get("summary"));
        assertEquals(404, get("/api/task?id=nope").status);
        assertEquals(404, post("/api/cancel", Json.map("id", "nope")).status);
    }

    private Map<String, Object> measured(String target) throws Exception {
        for (int i = 0; ; i++) {
            Reply r = get(target);
            assertEquals(r.text(), 200, r.status);
            if (Boolean.TRUE.equals(r.json().get("done"))) return r.json();
            assertTrue("never finished", i < 500);
            Thread.sleep(10);
        }
    }

    @Test public void folderSizesAndTheStorageChart() throws Exception {
        write(new File(drive, "roms/snes/a.sfc"), "12345");
        write(new File(drive, "roms/b.sfc"), "123");
        write(new File(drive, "top.txt"), "1");
        assertEquals(401, get("/api/sizes?path=" + q(drive)).status);
        assertEquals(401, get("/api/usage?path=" + q(drive)).status);
        assertEquals(401, get("/api/thumb?path=" + q(drive + "/top.txt")).status);
        signIn();
        Map<String, Object> sizes = measured("/api/sizes?path=" + q(drive));
        Map<String, Object> roms = Json.object(Json.object(sizes.get("folders")).get("roms"));
        assertEquals(8, ((Number) roms.get("bytes")).intValue());
        assertEquals(3, ((Number) roms.get("items")).intValue());

        Map<String, Object> usage = measured("/api/usage?path=" + q(drive));
        assertEquals(9, ((Number) usage.get("bytes")).intValue());
        assertNull(usage.get("parent"));
        List<?> parts = (List<?>) usage.get("parts");
        assertEquals("roms", Json.object(parts.get(0)).get("name"));
        assertEquals("free", Json.object(parts.get(parts.size() - 1)).get("kind"));

        // A change made from the browser is measured again.
        assertEquals(200, upload(drive, "roms/c.sfc", "1234", "keep").status);
        assertEquals(12, ((Number) measured("/api/usage?path=" + q(drive + "/roms")).get("bytes")).intValue());

        for (String target : new String[] {"/api/sizes", "/api/usage", "/api/thumb"}) {
            assertEquals(target, 403, get(target + "?path=" + q(outside)).status);
        }
        // This host makes no pictures.
        assertEquals(404, get("/api/thumb?path=" + q(drive + "/top.txt")).status);
    }

    @Test public void signingOut() throws IOException {
        signIn();
        assertEquals(200, get("/api/roots").status);
        assertEquals("127.0.0.1", server.client());
        assertEquals(200, post("/api/logout", Json.map()).status);
        assertEquals(401, get("/api/roots").status);
        assertEquals(404, post("/nothing", Json.map()).status);
    }
}
