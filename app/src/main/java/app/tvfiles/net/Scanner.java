package app.tvfiles.net;

import app.tvfiles.core.Progress;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Inet4Address;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;

/** Finds computers on the local network that offer Windows file sharing. */
public final class Scanner {
    public static final int SMB_PORT = 445;

    private Scanner() {}

    /**
     * The other addresses on a network. Large networks are narrowed to the 254 addresses
     * around our own, which covers home routers.
     */
    static List<String> neighbours(byte[] own, int prefix) {
        List<String> out = new ArrayList<>();
        if (own.length != 4 || prefix >= 31) return out;
        int bits = 32 - Math.max(24, prefix);
        int address = ((own[0] & 255) << 24) | ((own[1] & 255) << 16) | ((own[2] & 255) << 8) | (own[3] & 255);
        int network = address & (-1 << bits);
        for (int host = 1; host < (1 << bits) - 1; host++) {
            int a = network | host;
            if (a == address) continue;
            out.add((a >>> 24) + "." + ((a >> 16) & 255) + "." + ((a >> 8) & 255) + "." + (a & 255));
        }
        return out;
    }

    /** Every address worth trying on the private networks this device is connected to. */
    public static Set<String> targets() {
        Set<String> out = new LinkedHashSet<>();
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback() || ni.isPointToPoint()) continue;
                for (InterfaceAddress a : ni.getInterfaceAddresses()) {
                    InetAddress ip = a.getAddress();
                    if (ip instanceof Inet4Address && ip.isSiteLocalAddress()) {
                        out.addAll(neighbours(ip.getAddress(), a.getNetworkPrefixLength()));
                    }
                }
            }
        } catch (IOException ignored) {
            // No network.
        }
        return out;
    }

    static boolean open(String ip, int port, int timeoutMs) {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress(ip, port), timeoutMs);
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    /** Calls found with the address and name (possibly null) of each computer. Blocks. */
    public static void scan(Iterable<String> addresses, int port, Progress progress,
            BiConsumer<String, String> found) {
        ExecutorService pool = Executors.newFixedThreadPool(48);
        try {
            for (String ip : addresses) {
                pool.execute(() -> {
                    if (progress.isCancelled() || !open(ip, port, 700)) return;
                    String name = null;
                    try {
                        InetAddress address = InetAddress.getByName(ip);
                        name = NetBios.name(address, NetBios.PORT, 800);
                        if (name == null) {
                            String dns = address.getCanonicalHostName();
                            if (!dns.equals(ip)) name = dns;
                        }
                    } catch (IOException ignored) {
                        // The address alone is still useful.
                    }
                    if (!progress.isCancelled()) found.accept(ip, name);
                });
            }
            pool.shutdown();
            while (!pool.awaitTermination(200, TimeUnit.MILLISECONDS)) {
                if (progress.isCancelled()) break;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            pool.shutdownNow();
        }
    }
}
