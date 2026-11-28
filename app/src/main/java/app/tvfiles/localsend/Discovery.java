package app.tvfiles.localsend;

import app.tvfiles.core.Json;
import java.io.Closeable;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.MulticastSocket;
import java.net.NetworkInterface;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Finds LocalSend devices with multicast announcements. */
public final class Discovery implements Closeable {
    private static final String GROUP = "224.0.0.167";

    private final Supplier<Device> self;
    private final Consumer<Device> seen;
    private final Client client;
    private final MulticastSocket socket;
    private final InetAddress group;
    private final List<NetworkInterface> interfaces = new ArrayList<>();
    private final ScheduledExecutorService sender = Executors.newScheduledThreadPool(2);

    public Discovery(Supplier<Device> self, Consumer<Device> seen, Client client) throws IOException {
        this.self = self;
        this.seen = seen;
        this.client = client;
        group = InetAddress.getByName(GROUP);
        socket = new MulticastSocket(null);
        socket.setReuseAddress(true);
        socket.bind(new InetSocketAddress(Device.PORT));
        for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
            try {
                if (!ni.isUp() || ni.isLoopback() || !ni.supportsMulticast() || !hasIpv4(ni)) continue;
                socket.joinGroup(new InetSocketAddress(group, Device.PORT), ni);
                interfaces.add(ni);
            } catch (IOException ignored) {
                // Some virtual interfaces refuse multicast.
            }
        }
        Thread listener = new Thread(this::listen, "localsend-discovery");
        listener.setDaemon(true);
        listener.start();
    }

    private static boolean hasIpv4(NetworkInterface ni) {
        for (InetAddress a : Collections.list(ni.getInetAddresses())) {
            if (a instanceof Inet4Address) return true;
        }
        return false;
    }

    /** Addresses to show to the user for manual connection. */
    public static List<String> addresses() {
        List<String> out = new ArrayList<>();
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (a instanceof Inet4Address) out.add(a.getHostAddress());
                }
            }
        } catch (IOException ignored) {
            // No network.
        }
        return out;
    }

    public void announce() {
        for (long delay : new long[] {100, 600, 2000}) {
            try {
                sender.schedule(() -> send(true), delay, TimeUnit.MILLISECONDS);
            } catch (RejectedExecutionException ignored) {
                return;
            }
        }
    }

    private synchronized void send(boolean announce) {
        Map<String, Object> m = self.get().toMap();
        m.put("announce", announce);
        byte[] data = Json.write(m).getBytes(StandardCharsets.UTF_8);
        for (NetworkInterface ni : interfaces) {
            try {
                socket.setNetworkInterface(ni);
                socket.send(new DatagramPacket(data, data.length, group, Device.PORT));
            } catch (IOException ignored) {
                // The interface may have just gone down.
            }
        }
    }

    private void listen() {
        byte[] buffer = new byte[4096];
        while (!socket.isClosed()) {
            try {
                DatagramPacket p = new DatagramPacket(buffer, buffer.length);
                socket.receive(p);
                Map<String, Object> m = Json.object(Json.parse(
                        new String(p.getData(), 0, p.getLength(), StandardCharsets.UTF_8)));
                Device peer = Device.from(m, p.getAddress().getHostAddress(), Device.PORT, "https");
                if (peer.fingerprint.equals(self.get().fingerprint)) continue;
                seen.accept(peer);
                if (Boolean.TRUE.equals(m.get("announce"))) {
                    sender.execute(() -> {
                        try {
                            client.register(peer, self.get());
                        } catch (IOException e) {
                            send(false);
                        }
                    });
                }
            } catch (IOException | IllegalArgumentException | RejectedExecutionException ignored) {
                // Bad packet, or closing.
            }
        }
    }

    @Override public void close() {
        sender.shutdownNow();
        socket.close();
    }
}
