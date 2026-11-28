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
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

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

    /**
     * Calls found with the address and name (possibly null) of each computer. A second, more
     * patient pass tries again those that didn't answer, since a computer whose network card is
     * dozing, or a busy Wi-Fi network, can be slow the first time. Blocks.
     */
    public static void scan(Iterable<String> addresses, int port, Progress progress,
            BiConsumer<String, String> found) {
        List<String> all = new ArrayList<>();
        for (String ip : addresses) all.add(ip);
        Set<String> answered = Collections.synchronizedSet(new HashSet<>());
        pass(all, port, 900, 48, progress, answered, found);
        all.removeAll(answered);
        pass(all, port, 2500, 64, progress, answered, found);
    }

    private static void pass(List<String> addresses, int port, int timeoutMs, int threads,
            Progress progress, Set<String> answered, BiConsumer<String, String> found) {
        each(addresses, threads, progress, ip -> {
            if (!open(ip, port, timeoutMs)) return;
            answered.add(ip);
            if (!progress.isCancelled()) found.accept(ip, nameOf(ip));
        });
    }

    /** A computer's network name, or null. */
    private static String nameOf(String ip) {
        try {
            InetAddress address = InetAddress.getByName(ip);
            String name = NetBios.name(address, NetBios.PORT, 800);
            if (name == null) name = NetBios.name(address, NetBios.PORT, 1500);
            if (name == null) {
                String dns = address.getCanonicalHostName();
                if (!dns.equals(ip)) name = dns;
            }
            return name;
        } catch (IOException e) {
            return null;
        }
    }

    /**
     * Finds computers that answer a general call: Windows discovery and name requests. This
     * finds some that are slow to accept connections, and tells apart those that answer but
     * keep file sharing closed, which go to blocked. Blocks.
     */
    public static void announced(Iterable<String> addresses, int port, Progress progress,
            BiConsumer<String, String> found, BiConsumer<String, String> blocked) {
        Map<String, String> heard = Collections.synchronizedMap(new LinkedHashMap<>());
        Thread windows = new Thread(() -> Wsd.search(3500, progress, ip -> heard.putIfAbsent(ip, "")),
                "wsd-search");
        windows.start();
        NetBios.sweep(addresses, NetBios.PORT, 1500, progress, heard::put);
        try {
            windows.join();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return;
        }
        List<String> candidates;
        synchronized (heard) {
            candidates = new ArrayList<>(heard.keySet());
        }
        each(candidates, 16, progress, ip -> {
            boolean sharing = open(ip, port, 3000) || open(ip, port, 3000);
            if (progress.isCancelled()) return;
            String name = heard.get(ip);
            if (name == null || name.isEmpty()) name = nameOf(ip);
            (sharing ? found : blocked).accept(ip, name);
        });
    }

    /** Runs a task for every address, several at once, until done or cancelled. */
    private static void each(List<String> addresses, int threads, Progress progress,
            Consumer<String> task) {
        if (addresses.isEmpty()) return;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            for (String ip : addresses) {
                pool.execute(() -> {
                    if (!progress.isCancelled()) task.accept(ip);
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
