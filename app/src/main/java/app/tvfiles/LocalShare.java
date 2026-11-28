package app.tvfiles;

import android.app.AlertDialog;
import android.net.wifi.WifiManager;
import android.text.InputType;
import android.util.Log;
import android.widget.EditText;
import app.tvfiles.core.Entry;
import app.tvfiles.core.FileSink;
import app.tvfiles.core.Format;
import app.tvfiles.core.Fs;
import app.tvfiles.core.Loc;
import app.tvfiles.core.PathUtil;
import app.tvfiles.core.Progress;
import app.tvfiles.localsend.Client;
import app.tvfiles.localsend.Device;
import app.tvfiles.localsend.Discovery;
import app.tvfiles.localsend.Identity;
import app.tvfiles.localsend.Item;
import app.tvfiles.localsend.Server;
import java.io.IOException;
import java.io.InputStream;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import javax.net.ssl.SSLContext;

/** Connects the LocalSend protocol to the app: receiving, discovery and sending. */
public final class LocalShare implements Server.Host {
    private final App app;
    private final ExecutorService control = Executors.newSingleThreadExecutor();
    private final Map<String, Device> peers = new ConcurrentHashMap<>();
    private volatile Identity identity;
    private volatile Client client;
    private Server server;
    private Discovery discovery;
    private WifiManager.MulticastLock multicast;
    private volatile String problem;
    private volatile Loc currentFolder;
    private volatile Prompts.Question<Loc> pending;

    LocalShare(App app) { this.app = app; }

    /** The folder on screen, offered as a destination for incoming files. */
    public void setCurrentFolder(Loc loc) { currentFolder = loc; }

    public String problem() { return problem; }

    public List<Device> peers() {
        List<Device> out = new ArrayList<>(peers.values());
        out.sort((a, b) -> a.alias.compareToIgnoreCase(b.alias));
        return out;
    }

    /** Starts or stops listening to match whether the app is visible or set to run in background. */
    public void update() { control.execute(this::apply); }

    /** Restarts discovery so that nearby devices announce themselves again. */
    public void search() {
        control.execute(() -> {
            peers.clear();
            apply();
            if (discovery != null) discovery.announce();
        });
    }

    private void apply() {
        boolean wanted = app.visible() || app.settings().background();
        if (!wanted) {
            if (server != null && server.busy()) return;
            stop();
            return;
        }
        if (server != null) return;
        try {
            if (identity == null) {
                identity = app.settings().identity();
                client = new Client(identity);
            }
            SSLContext tls = identity.context(null);
            server = new Server(tls.getServerSocketFactory().createServerSocket(Device.PORT), this);
            problem = null;
        } catch (IOException | GeneralSecurityException | RuntimeException e) {
            Log.w("TVFiles", "LocalSend", e);
            problem = "Can't receive: " + e.getMessage()
                    + ". Another LocalSend app may be running on this TV.";
            return;
        }
        try {
            WifiManager wifi = app.getApplicationContext().getSystemService(WifiManager.class);
            multicast = wifi.createMulticastLock("tvfiles");
            multicast.setReferenceCounted(false);
            multicast.acquire();
            discovery = new Discovery(this::self, this::seen, client);
            discovery.announce();
        } catch (IOException | RuntimeException e) {
            Log.w("TVFiles", "Discovery", e);
            problem = "Automatic discovery is unavailable. Enter addresses manually.";
        }
        if (app.settings().background()) app.jobs().keepAlive();
    }

    private void stop() {
        if (discovery != null) discovery.close();
        discovery = null;
        if (server != null) server.close();
        server = null;
        if (multicast != null && multicast.isHeld()) multicast.release();
    }

    @Override public Device self() {
        return new Device(app.settings().alias(), identity.fingerprint, "", Device.PORT, "https");
    }

    @Override public String pin() { return app.settings().pin(); }

    @Override public void seen(Device peer) {
        if (!peer.fingerprint.isEmpty()) peers.put(peer.fingerprint, peer);
    }

    @Override public Server.Approval approve(Device sender, Map<String, Item> files) throws Exception {
        long total = 0;
        for (Item f : files.values()) total += f.size;
        Loc fallbackFolder = app.settings().receiveFolder();
        Loc destination;
        if (app.visible()) {
            StringBuilder names = new StringBuilder();
            int shown = 0;
            for (Item f : files.values()) {
                if (shown++ == 5) {
                    names.append("\n…");
                    break;
                }
                names.append('\n').append(f.name);
            }
            String message = sender.alias + " (" + sender.ip + ") wants to send " + files.size()
                    + " file(s), " + Format.size(total) + ":" + names;
            Loc here = currentFolder;
            List<Loc> choices = new ArrayList<>();
            List<String> labels = new ArrayList<>();
            choices.add(fallbackFolder);
            labels.add("Save to " + app.places().describe(fallbackFolder));
            if (here != null && !here.equals(fallbackFolder)) {
                choices.add(here);
                labels.add("Save here: " + app.places().describe(here));
            }
            labels.add("Decline");
            pending = Prompts.post((activity, answer) -> new AlertDialog.Builder(activity)
                    .setCustomTitle(Prompts.heading(activity, message))
                    .setItems(labels.toArray(new String[0]),
                            (d, i) -> answer.accept(i < choices.size() ? choices.get(i) : null)), null);
            destination = pending.await(60_000, null);
            pending = null;
        } else {
            // Nobody can answer, so only senders who know the PIN are accepted.
            destination = app.settings().pin().isEmpty() ? null : fallbackFolder;
        }
        if (destination == null) return null;
        Fs fs = app.places().fs(destination.fs);
        if (fs == null) throw new IOException("The receive folder is no longer available");
        makeFolders(fs, destination.path);
        long free = fs.freeSpace(destination.path);
        if (free >= 0 && total > free) throw new IOException("Not enough free space");
        return new Incoming(fs, destination.path, app.jobs().external("Receiving from " + sender.alias),
                files.size());
    }

    @Override public void withdrawn() {
        Prompts.Question<Loc> q = pending;
        if (q != null) q.withdraw();
    }

    private static void makeFolders(Fs fs, String path) throws IOException {
        Entry e = fs.stat(path);
        if (e != null && e.dir) return;
        if (!path.equals("/")) makeFolders(fs, PathUtil.parent(path));
        fs.mkdir(path);
    }

    private final class Incoming implements Server.Approval {
        private final Fs fs;
        private final String root;
        private final Jobs.Job job;
        private final int expected;

        Incoming(Fs fs, String root, Jobs.Job job, int expected) {
            this.fs = fs;
            this.root = root;
            this.job = job;
            this.expected = expected;
        }

        @Override public Progress progress() { return job; }

        @Override public Server.Output open(Item file) throws IOException {
            List<String> parts = PathUtil.safeSegments(file.name);
            if (parts == null) throw new IOException("Unsafe file name");
            String dir = root;
            synchronized (this) {
                for (int i = 0; i < parts.size() - 1; i++) {
                    dir = PathUtil.join(dir, parts.get(i));
                    fs.mkdir(dir);
                }
            }
            String folder = dir;
            String name = parts.get(parts.size() - 1);
            FileSink sink = new FileSink(fs, folder);
            return new Server.Output() {
                @Override public void write(byte[] b, int off, int len) throws IOException {
                    sink.write(b, off, len);
                }
                @Override public void commit() throws IOException {
                    synchronized (Incoming.this) {
                        // Never overwrite: a received duplicate gets a number.
                        String free = PathUtil.uniqueName(name, false, n -> {
                            try {
                                return fs.stat(PathUtil.join(folder, n)) != null;
                            } catch (IOException e) {
                                throw new IllegalStateException(e.getMessage(), e);
                            }
                        });
                        sink.commit(free, false, file.modified);
                    }
                }
                @Override public void abort() { sink.abort(); }
            };
        }

        @Override public void finished(int received, String problem) {
            job.finish("Received " + received + " of " + expected + " file(s)"
                    + (problem == null ? "" : ". " + problem));
            update();
        }
    }

    /** Looks up a typed address, "host" or "host:port". Blocks. */
    public Device find(String address) throws IOException {
        if (client == null) throw new IOException(problem == null ? "LocalSend is still starting" : problem);
        String host = address.trim();
        int port = Device.PORT;
        int colon = host.lastIndexOf(':');
        if (colon > 0 && host.indexOf(':') == colon) {
            try {
                port = Integer.parseInt(host.substring(colon + 1));
            } catch (NumberFormatException e) {
                throw new IOException("Bad port number");
            }
            host = host.substring(0, colon);
        }
        return client.find(host, port, self());
    }

    public void send(Device peer, Fs fs, List<String> paths) {
        app.jobs().runNetwork("Sending to " + peer.alias, job -> {
            if (client == null) throw new IOException("LocalSend is not ready");
            Map<Item, String> files = new LinkedHashMap<>();
            for (String path : paths) collect(fs, path, PathUtil.name(path), files, job);
            if (files.isEmpty()) return "There are no files to send (empty folders can't be sent)";
            List<Item> list = new ArrayList<>(files.keySet());
            job.setCurrent("Waiting for " + peer.alias + " to accept");
            Client.Offer offer = null;
            String pin = null;
            while (offer == null) {
                try {
                    offer = client.offer(peer, self(), list, pin, job);
                } catch (Client.PinRequired e) {
                    pin = askPin(peer.alias, job);
                    if (pin == null) return "Cancelled";
                }
            }
            long total = 0;
            for (Item f : list) if (offer.tokens.containsKey(f.id)) total += f.size;
            job.setTotal(total);
            int sent = 0;
            boolean complete = false;
            try {
                for (Item f : list) {
                    if (!offer.tokens.containsKey(f.id)) continue;
                    job.check();
                    job.setCurrent(f.name);
                    try (InputStream in = fs.openRead(files.get(f))) {
                        client.upload(peer, offer, f, in, job);
                    }
                    sent++;
                }
                complete = true;
            } finally {
                if (!complete) client.cancel(peer, offer.sessionId);
            }
            return "Sent " + sent + " of " + list.size() + " file(s)";
        });
    }

    private static void collect(Fs fs, String path, String name, Map<Item, String> out, Progress progress)
            throws IOException {
        progress.check();
        Entry e = fs.stat(path);
        if (e == null) throw new IOException("No longer exists: " + name);
        if (!e.dir) {
            if (out.size() >= 20000) throw new IOException("Too many files for one transfer");
            out.put(new Item("f" + out.size(), name, e.size, e.modified, null), path);
        } else if (!e.link) {
            for (Entry child : fs.list(path)) {
                collect(fs, PathUtil.join(path, child.name), name + "/" + child.name, out, progress);
            }
        }
    }

    private static String askPin(String alias, Progress progress) {
        return Prompts.<String>post((activity, answer) -> {
            EditText input = new EditText(activity);
            input.setInputType(InputType.TYPE_CLASS_TEXT);
            input.setSingleLine(true);
            return new AlertDialog.Builder(activity)
                    .setTitle("PIN for " + alias)
                    .setView(input)
                    .setPositiveButton("Send", (d, w) -> answer.accept(input.getText().toString()))
                    .setNegativeButton("Cancel", (d, w) -> answer.accept(null));
        }, null).await(0, progress::isCancelled);
    }

    public static List<String> addresses() { return Discovery.addresses(); }
}
