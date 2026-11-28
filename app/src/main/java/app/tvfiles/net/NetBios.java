package app.tvfiles.net;

import app.tvfiles.core.Progress;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.PortUnreachableException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.function.BiConsumer;

/** Asks a computer for its Windows name (a NetBIOS node status request). */
public final class NetBios {
    public static final int PORT = 137;

    private NetBios() {}

    static byte[] request() {
        byte[] p = new byte[50];
        p[0] = 0x54; // Transaction id.
        p[1] = 0x56;
        p[5] = 1; // One question.
        p[12] = 32; // The name "*", padded with zeroes, each half-byte as a letter.
        byte[] name = new byte[16];
        name[0] = '*';
        for (int i = 0; i < 16; i++) {
            p[13 + 2 * i] = (byte) ('A' + ((name[i] >> 4) & 15));
            p[14 + 2 * i] = (byte) ('A' + (name[i] & 15));
        }
        p[47] = 0x21; // NBSTAT.
        p[49] = 1; // Internet class.
        return p;
    }

    /** The computer name in a node status reply, or null. */
    static String parse(byte[] p, int length) {
        // Header (12), name (34), type, class, TTL, data length, then the count of names.
        int at = 12 + 34 + 10;
        if (length <= at || (p[2] & 0x80) == 0) return null;
        int count = p[at++] & 255;
        for (int i = 0; i < count && at + 18 <= length; i++, at += 18) {
            boolean group = (p[at + 16] & 0x80) != 0;
            // Suffix 0 on a unique name is the computer itself.
            if (p[at + 15] == 0 && !group) {
                String name = new String(p, at, 15, StandardCharsets.US_ASCII).trim();
                return name.isEmpty() ? null : name;
            }
        }
        return null;
    }

    public static String name(InetAddress address, int port, int timeoutMs) {
        try (DatagramSocket socket = new DatagramSocket()) {
            socket.setSoTimeout(timeoutMs);
            byte[] request = request();
            socket.send(new DatagramPacket(request, request.length, address, port));
            byte[] buffer = new byte[1024];
            DatagramPacket reply = new DatagramPacket(buffer, buffer.length);
            socket.receive(reply);
            if (!reply.getAddress().equals(address)) return null;
            return parse(Arrays.copyOf(buffer, reply.getLength()), reply.getLength());
        } catch (IOException e) {
            return null;
        }
    }

    /**
     * Asks many computers for their names at once, twice over, and calls answered with the
     * address and name of each that replies. Blocks for about twice the wait.
     */
    static void sweep(Iterable<String> addresses, int port, int waitMs, Progress progress,
            BiConsumer<String, String> answered) {
        Set<String> seen = new HashSet<>();
        try (DatagramSocket socket = new DatagramSocket()) {
            socket.setSoTimeout(100);
            byte[] request = request();
            byte[] buffer = new byte[1024];
            for (int round = 0; round < 2; round++) {
                for (String ip : addresses) {
                    if (progress.isCancelled()) return;
                    if (seen.contains(ip)) continue;
                    try {
                        socket.send(new DatagramPacket(request, request.length,
                                InetAddress.getByName(ip), port));
                    } catch (IOException ignored) {
                        // An unreachable address doesn't stop the others.
                    }
                }
                long end = System.currentTimeMillis() + waitMs;
                while (!progress.isCancelled() && System.currentTimeMillis() < end) {
                    DatagramPacket reply = new DatagramPacket(buffer, buffer.length);
                    try {
                        socket.receive(reply);
                    } catch (SocketTimeoutException e) {
                        continue;
                    } catch (PortUnreachableException e) {
                        continue;
                    }
                    String name = parse(Arrays.copyOf(buffer, reply.getLength()), reply.getLength());
                    String ip = reply.getAddress().getHostAddress();
                    if (name != null && seen.add(ip)) answered.accept(ip, name);
                }
            }
        } catch (IOException ignored) {
            // The other kinds of search carry on.
        }
    }

    /** True if two computer names refer to the same machine. */
    public static boolean same(String a, String b) {
        return a != null && b != null && !a.isEmpty()
                && shorten(a).equals(shorten(b));
    }

    /** NetBIOS names are the first 15 characters of the host name, without a domain. */
    private static String shorten(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        int dot = n.indexOf('.');
        if (dot > 0) n = n.substring(0, dot);
        return n.length() > 15 ? n.substring(0, 15) : n;
    }
}
