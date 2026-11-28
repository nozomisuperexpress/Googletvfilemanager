package app.tvfiles.net;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import app.tvfiles.core.Progress;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.junit.Test;

public class NetTest {

    @Test public void neighbourAddresses() {
        byte[] own = {(byte) 192, (byte) 168, 1, 20};
        List<String> list = Scanner.neighbours(own, 24);
        assertEquals(253, list.size());
        assertTrue(list.contains("192.168.1.1") && list.contains("192.168.1.254"));
        assertTrue(!list.contains("192.168.1.20") && !list.contains("192.168.1.255"));
        assertEquals("large networks are narrowed", 253, Scanner.neighbours(own, 16).size());
        assertTrue(Scanner.neighbours(own, 32).isEmpty());
    }

    private static byte[] reply() {
        byte[] p = new byte[12 + 34 + 10 + 1 + 36];
        p[2] = (byte) 0x84;
        int at = 56;
        p[at++] = 2;
        put(p, at, "WORKGROUP      ", true);
        put(p, at + 18, "DESKTOP-PC     ", false);
        return p;
    }

    private static void put(byte[] p, int at, String name, boolean group) {
        System.arraycopy(name.getBytes(StandardCharsets.US_ASCII), 0, p, at, 15);
        if (group) p[at + 16] = (byte) 0x80;
    }

    @Test public void asksAComputerItsName() throws Exception {
        InetAddress local = InetAddress.getByName("127.0.0.1");
        try (DatagramSocket server = new DatagramSocket(0, local)) {
            server.setSoTimeout(5000);
            Thread answer = new Thread(() -> {
                try {
                    DatagramPacket in = new DatagramPacket(new byte[100], 100);
                    server.receive(in);
                    byte[] out = reply();
                    server.send(new DatagramPacket(out, out.length, in.getSocketAddress()));
                } catch (IOException ignored) {
                    // The test fails below.
                }
            });
            answer.start();
            assertEquals("DESKTOP-PC", NetBios.name(local, server.getLocalPort(), 3000));
            answer.join();
        }
        assertNull(NetBios.parse(new byte[20], 20));
        assertEquals(50, NetBios.request().length);
        assertTrue(NetBios.same("desktop-pc.lan", "DESKTOP-PC"));
        assertTrue(!NetBios.same("", ""));
    }

    @Test public void scanReportsOpenPorts() throws Exception {
        try (ServerSocket open = new ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))) {
            List<String> found = Collections.synchronizedList(new ArrayList<>());
            Scanner.scan(Collections.singletonList("127.0.0.1"), open.getLocalPort(), new Progress(),
                    (ip, name) -> found.add(ip));
            assertEquals(Collections.singletonList("127.0.0.1"), found);
        }
    }

    @Test public void asksManyComputersForTheirNames() throws Exception {
        try (DatagramSocket computer = new DatagramSocket(0, InetAddress.getByName("127.0.0.1"))) {
            computer.setSoTimeout(3000);
            Thread answering = new Thread(() -> {
                try {
                    DatagramPacket question = new DatagramPacket(new byte[512], 512);
                    computer.receive(question);
                    byte[] answer = reply();
                    computer.send(new DatagramPacket(answer, answer.length, question.getSocketAddress()));
                } catch (IOException ignored) {
                    // The assertion below reports it.
                }
            });
            answering.start();
            List<String> heard = new ArrayList<>();
            NetBios.sweep(Collections.singletonList("127.0.0.1"), computer.getLocalPort(), 600,
                    new Progress(), (ip, name) -> heard.add(ip + " " + name));
            answering.join();
            assertEquals(Collections.singletonList("127.0.0.1 DESKTOP-PC"), heard);
        }
    }

    @Test public void recognisesComputersAmongDiscoveryReplies() {
        assertTrue(Wsd.probe("abc").contains("urn:uuid:abc"));
        assertTrue(Wsd.isComputer("<wsd:ProbeMatches><wsd:ProbeMatch>"
                + "<wsd:Types>wsdp:Device pub:Computer</wsd:Types></wsd:ProbeMatch></wsd:ProbeMatches>"));
        assertTrue(!Wsd.isComputer("<wsd:ProbeMatch><wsd:Types>wsdp:Device wprt:PrintDeviceType"));
        assertTrue(!Wsd.isComputer(Wsd.probe("abc")));
    }
}
