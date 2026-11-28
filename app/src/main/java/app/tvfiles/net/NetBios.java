package app.tvfiles.net;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Locale;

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
