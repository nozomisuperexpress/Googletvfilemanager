package app.tvfiles.web;

import java.io.IOException;
import java.io.InputStream;
import java.io.UnsupportedEncodingException;
import java.net.InetAddress;
import java.net.URLDecoder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** One HTTP request, read as far as the end of its headers. */
final class Request {
    /** The first line names every item of a ZIP download, so it may be long. */
    private static final int MAX_TARGET = 512 * 1024;
    private static final int MAX_LINE = 8 * 1024;
    private static final int MAX_HEADERS = 64;

    String method = "";
    String path = "";
    final Map<String, List<String>> query = new HashMap<>();
    final Map<String, String> headers = new HashMap<>();
    InetAddress from;
    Body body;

    /** The request body, ending after the declared length. */
    static final class Body extends InputStream {
        private final InputStream in;
        private long left;

        Body(InputStream in, long length) {
            this.in = in;
            this.left = length;
        }

        long left() { return left; }

        @Override public int read() throws IOException {
            byte[] one = new byte[1];
            return read(one, 0, 1) < 0 ? -1 : one[0] & 0xff;
        }

        @Override public int read(byte[] buffer, int offset, int length) throws IOException {
            if (left <= 0) return -1;
            int n = in.read(buffer, offset, (int) Math.min(length, left));
            if (n < 0) throw new IOException("The connection ended early");
            left -= n;
            return n;
        }
    }

    String first(String name) {
        List<String> values = query.get(name);
        return values == null ? null : values.get(0);
    }

    List<String> all(String name) {
        List<String> values = query.get(name);
        return values == null ? new ArrayList<>() : values;
    }

    /** A cookie's value, or null. */
    String cookie(String name) {
        String all = headers.get("cookie");
        if (all == null) return null;
        for (String part : all.split(";")) {
            int eq = part.indexOf('=');
            if (eq > 0 && part.substring(0, eq).trim().equals(name)) return part.substring(eq + 1).trim();
        }
        return null;
    }

    static Request read(InputStream in) throws IOException {
        Request r = new Request();
        String[] start = line(in, MAX_TARGET).split(" ");
        if (start.length != 3 || !start[2].startsWith("HTTP/1.")) throw new IOException("Not a web request");
        r.method = start[0];
        String target = start[1];
        int q = target.indexOf('?');
        r.path = q < 0 ? target : target.substring(0, q);
        if (q >= 0) {
            for (String pair : target.substring(q + 1).split("&")) {
                if (pair.isEmpty()) continue;
                int eq = pair.indexOf('=');
                String name = decode(eq < 0 ? pair : pair.substring(0, eq));
                String value = eq < 0 ? "" : decode(pair.substring(eq + 1));
                r.query.computeIfAbsent(name, k -> new ArrayList<>()).add(value);
            }
        }
        for (int i = 0; ; i++) {
            String header = line(in, MAX_LINE);
            if (header.isEmpty()) break;
            if (i >= MAX_HEADERS) throw new IOException("Too many headers");
            int colon = header.indexOf(':');
            if (colon <= 0) continue;
            r.headers.put(header.substring(0, colon).trim().toLowerCase(Locale.ROOT),
                    header.substring(colon + 1).trim());
        }
        long length = 0;
        String declared = r.headers.get("content-length");
        if (declared != null) {
            try {
                length = Long.parseLong(declared);
            } catch (NumberFormatException e) {
                throw new IOException("Bad length");
            }
            if (length < 0) throw new IOException("Bad length");
        }
        r.body = new Body(in, length);
        return r;
    }

    private static String decode(String s) {
        try {
            return URLDecoder.decode(s, "UTF-8");
        } catch (UnsupportedEncodingException e) {
            throw new AssertionError(e);
        }
    }

    private static String line(InputStream in, int max) throws IOException {
        StringBuilder b = new StringBuilder();
        while (true) {
            int c = in.read();
            if (c < 0) throw new IOException("The connection ended early");
            if (c == '\n') return b.toString();
            if (c != '\r') b.append((char) c);
            if (b.length() > max) throw new IOException("Line too long");
        }
    }
}
