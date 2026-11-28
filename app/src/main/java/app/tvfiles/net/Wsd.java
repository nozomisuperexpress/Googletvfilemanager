package app.tvfiles.net;

import app.tvfiles.core.Progress;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InterfaceAddress;
import java.net.MulticastSocket;
import java.net.NetworkInterface;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Web Services Discovery, the way current versions of Windows announce themselves on a network.
 * One question is sent to everyone, and computers reply.
 */
final class Wsd {
    private static final String GROUP = "239.255.255.250";
    private static final int PORT = 3702;

    private Wsd() {}

    static String probe(String id) {
        return "<?xml version=\"1.0\" encoding=\"utf-8\"?>"
                + "<soap:Envelope xmlns:soap=\"http://www.w3.org/2003/05/soap-envelope\""
                + " xmlns:wsa=\"http://schemas.xmlsoap.org/ws/2004/08/addressing\""
                + " xmlns:wsd=\"http://schemas.xmlsoap.org/ws/2005/04/discovery\""
                + " xmlns:wsdp=\"http://schemas.xmlsoap.org/ws/2006/02/devprof\">"
                + "<soap:Header>"
                + "<wsa:To>urn:schemas-xmlsoap-org:ws:2005:04:discovery</wsa:To>"
                + "<wsa:Action>http://schemas.xmlsoap.org/ws/2005/04/discovery/Probe</wsa:Action>"
                + "<wsa:MessageID>urn:uuid:" + id + "</wsa:MessageID>"
                + "</soap:Header>"
                + "<soap:Body><wsd:Probe><wsd:Types>wsdp:Device</wsd:Types></wsd:Probe></soap:Body>"
                + "</soap:Envelope>";
    }

    /** Whether a reply comes from a computer, as opposed to a printer or other device. */
    static boolean isComputer(String reply) {
        return reply.contains("ProbeMatch") && reply.contains(":Computer");
    }

    /** Asks on every local network and calls answered with each replying computer's address. */
    static void search(int waitMs, Progress progress, Consumer<String> answered) {
        List<MulticastSocket> sockets = new ArrayList<>();
        try {
            byte[] question = probe(UUID.randomUUID().toString()).getBytes(StandardCharsets.UTF_8);
            InetAddress group = InetAddress.getByName(GROUP);
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback() || ni.isPointToPoint() || !privateNetwork(ni)) continue;
                try {
                    MulticastSocket socket = new MulticastSocket();
                    sockets.add(socket);
                    socket.setNetworkInterface(ni);
                    socket.setSoTimeout(100);
                    // Sent twice, since a single packet is easily lost over Wi-Fi.
                    for (int i = 0; i < 2; i++) {
                        socket.send(new DatagramPacket(question, question.length, group, PORT));
                    }
                } catch (IOException ignored) {
                    // Another network may still work.
                }
            }
            byte[] buffer = new byte[16 * 1024];
            long end = System.currentTimeMillis() + waitMs;
            while (!sockets.isEmpty() && !progress.isCancelled() && System.currentTimeMillis() < end) {
                for (MulticastSocket socket : sockets) {
                    DatagramPacket reply = new DatagramPacket(buffer, buffer.length);
                    try {
                        socket.receive(reply);
                    } catch (SocketTimeoutException e) {
                        continue;
                    }
                    String text = new String(buffer, 0, reply.getLength(), StandardCharsets.UTF_8);
                    if (reply.getAddress() instanceof Inet4Address && isComputer(text)) {
                        answered.accept(reply.getAddress().getHostAddress());
                    }
                }
            }
        } catch (IOException ignored) {
            // The other kinds of search carry on.
        } finally {
            for (MulticastSocket socket : sockets) socket.close();
        }
    }

    private static boolean privateNetwork(NetworkInterface ni) {
        for (InterfaceAddress a : ni.getInterfaceAddresses()) {
            if (a.getAddress() instanceof Inet4Address && a.getAddress().isSiteLocalAddress()) return true;
        }
        return false;
    }
}
