package app.tvfiles.localsend;

import app.tvfiles.core.Json;
import java.util.Map;

/** A LocalSend device, either this one or a peer. */
public final class Device {
    public static final int PORT = 53317;
    public static final String VERSION = "2.1";

    public final String alias;
    public final String fingerprint;
    public final String ip;
    public final int port;
    public final String protocol;

    /** "mobile", "desktop", "web", "headless", "server" or "". */
    public final String type;

    public Device(String alias, String fingerprint, String ip, int port, String protocol) {
        this(alias, fingerprint, ip, port, protocol, "");
    }

    public Device(String alias, String fingerprint, String ip, int port, String protocol, String type) {
        this.type = type;
        this.alias = alias;
        this.fingerprint = fingerprint;
        this.ip = ip;
        this.port = port;
        this.protocol = protocol;
    }

    public boolean https() { return !"http".equals(protocol); }

    public Map<String, Object> toMap() {
        return Json.map("alias", alias, "version", VERSION, "deviceModel", "Android TV",
                "deviceType", "desktop", "fingerprint", fingerprint, "port", port,
                "protocol", protocol, "download", false);
    }

    /** Port and protocol may be missing from some replies, so the caller supplies defaults. */
    public static Device from(Map<String, Object> m, String ip, int defaultPort, String defaultProtocol) {
        String alias = Json.string(m, "alias", "Unknown device");
        if (alias.length() > 60) alias = alias.substring(0, 60);
        long port = Json.number(m, "port", defaultPort);
        if (port < 1 || port > 65535) port = defaultPort;
        String protocol = Json.string(m, "protocol", defaultProtocol);
        return new Device(alias, Json.string(m, "fingerprint", ""), ip, (int) port,
                "http".equals(protocol) ? "http" : "https", Json.string(m, "deviceType", ""));
    }
}
