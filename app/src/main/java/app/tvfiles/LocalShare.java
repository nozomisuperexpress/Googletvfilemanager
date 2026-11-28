package app.tvfiles;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.net.wifi.WifiManager;
import android.text.InputType;
import android.util.Log;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import app.tvfiles.core.Entry;
import app.tvfiles.core.FileSink;
import app.tvfiles.core.Format;
import app.tvfiles.core.Fs;
import app.tvfiles.core.Json;
import app.tvfiles.core.Loc;
import app.tvfiles.core.PathUtil;
import app.tvfiles.core.Progress;
import app.tvfiles.core.Virtual;
import app.tvfiles.localsend.Client;
import app.tvfiles.localsend.Device;
import app.tvfiles.localsend.Discovery;
import app.tvfiles.localsend.Identity;
import app.tvfiles.localsend.Item;
import app.tvfiles.localsend.Server;
import app.tvfiles.localsend.Transfers;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import javax.net.ssl.SSLContext;

/** Connects the LocalSend protocol to the app: receiving, discovery, sending and history. */
public final class LocalShare implements Server.Host {
    private static final int MAX_MESSAGE = 100_000;

    private final App app;
    private final ExecutorService control = Executors.newSingleThreadExecutor();
    private final Map<String, Device> peers = new ConcurrentHashMap<>();
    private final Transfers transfers = new Transfers();
    private volatile Identity identity;
    private volatile Client client;
    private Server server;
    private Discovery discovery;
    private WifiManager.MulticastLock multicast;
    private volatile String problem;
    private volatile Loc currentFolder;
    private volatile Prompts.Question<Choice> pending;
    /** Set by Quit: nothing listens until the app is opened again. */
    private volatile boolean quit;

    /** What the person accepted from an incoming offer. */
    private static final class Choice {
        final Set<String> ids;
        final Loc folder;
        Choice(Set<String> ids, Loc folder) {
            this.ids = ids;
            this.folder = folder;
        }
    }

    LocalShare(App app) {
        this.app = app;
        transfers.load(app.settings().history());
    }

    /** The folder on screen, offered as a destination for incoming files. */
    public void setCurrentFolder(Loc loc) { currentFolder = loc; }

    public String problem() { return problem; }
    public Transfers transfers() { return transfers; }

    public void clearHistory() {
        transfers.clearFinished();
        saveHistory();
    }

    private void saveHistory() { app.settings().setHistory(transfers.save()); }

    public List<Device> peers() {
        List<Device> out = new ArrayList<>(peers.values());
        out.sort((a, b) -> a.alias.compareToIgnoreCase(b.alias));
        return out;
    }

    // ---- Favorites

    public synchronized List<Device> favorites() {
        List<Device> out = new ArrayList<>();
        try {
            Object saved = Json.parse(app.settings().favorites());
            for (Object o : (List<?>) saved) {
                Map<String, Object> m = Json.object(o);
                out.add(Device.from(m, Json.string(m, "ip", ""), Device.PORT, "https"));
            }
        } catch (IllegalArgumentException | ClassCastException ignored) {
            // Unreadable favorites are treated as none.
        }
        return out;
    }

    public synchronized boolean isFavorite(String fingerprint) {
        for (Device d : favorites()) if (d.fingerprint.equals(fingerprint)) return true;
        return false;
    }

    public synchronized void setFavorite(Device device, boolean favorite) {
        List<Object> out = new ArrayList<>();
        List<Device> all = favorites();
        all.removeIf(d -> d.fingerprint.equals(device.fingerprint));
        if (favorite && !device.fingerprint.isEmpty()) all.add(device);
        for (Device d : all) {
            Map<String, Object> m = d.toMap();
            m.put("deviceType", d.type);
            m.put("ip", d.ip);
            out.add(m);
        }
        app.settings().setFavorites(Json.write(out));
        transfers.changed();
    }

    /**
     * A sender merely claims to be a favorite. It counts only if the computer at its address
     * proves it holds that favorite's certificate. Blocks.
     */
    private boolean provenFavorite(Device sender) {
        if (client == null || !sender.https() || !isFavorite(sender.fingerprint)) return false;
        try {
            client.register(sender, self());
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    // ---- Listening

    void shutdown() {
        quit = true;
        control.execute(() -> {
            stop();
            peers.clear();
        });
    }

    void resume() {
        if (!quit) return;
        quit = false;
        update();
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
        if (quit) {
            stop();
            return;
        }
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

    // ---- Receiving

    /** Without anyone watching, only PIN holders and proven favorites are let in. */
    private boolean unattendedAllowed(boolean favorite) {
        return !app.settings().pin().isEmpty() || favorite;
    }

    @Override public Server.Approval approve(Device sender, Map<String, Item> files) throws Exception {
        Settings.QuickSave quick = app.settings().quickSave();
        boolean favorite = quick != Settings.QuickSave.OFF && provenFavorite(sender);
        boolean automatic = favorite || quick == Settings.QuickSave.EVERYONE;
        Loc fallback = app.settings().receiveFolder();
        Choice choice;
        if (app.visible() && !automatic) {
            Loc here = currentFolder;
            pending = Prompts.post((activity, answer) -> offerDialog(activity, sender, files, fallback,
                    here, answer), null);
            choice = pending.await(120_000, null);
            pending = null;
        } else if (app.visible() || unattendedAllowed(favorite)) {
            choice = new Choice(files.keySet(), fallback);
        } else {
            choice = null;
        }
        if (choice == null || choice.ids.isEmpty()) return null;
        Fs fs = app.places().fs(choice.folder.fs);
        if (fs == null) throw new IOException("The receive folder is no longer available");
        makeFolders(fs, choice.folder.path);
        long total = 0;
        for (Item f : files.values()) if (choice.ids.contains(f.id)) total += f.size;
        long free = fs.freeSpace(choice.folder.path);
        if (free >= 0 && total > free) throw new IOException("Not enough free space");

        Transfers.Record record = transfers.add(false, sender.alias, sender.fingerprint, sender.ip,
                System.currentTimeMillis());
        record.folder = choice.folder.toString();
        Map<String, Transfers.File> rows = new HashMap<>();
        for (Item f : files.values()) {
            if (!choice.ids.contains(f.id)) continue;
            Transfers.File row = new Transfers.File(f.name, f.size, null);
            rows.put(f.id, row);
            record.files.add(row);
        }
        record.state = Transfers.State.ACTIVE;
        Jobs.Job job = app.jobs().external("Receiving from " + sender.alias);
        record.cancel = job::cancel;
        transfers.changed();
        return new Incoming(fs, choice.folder.path, job, record, rows);
    }

    private static AlertDialog.Builder offerDialog(Activity activity, Device sender,
            Map<String, Item> files, Loc fallback, Loc here,
            java.util.function.Consumer<Choice> answer) {
        List<Item> list = new ArrayList<>(files.values());
        long total = 0;
        List<String> labels = new ArrayList<>();
        for (Item f : list) {
            total += f.size;
            labels.add(f.name + "   (" + Format.size(f.size) + ")");
        }
        float density = activity.getResources().getDisplayMetrics().density;
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding((int) (16 * density), 0, (int) (16 * density), 0);

        ListView view = new ListView(activity);
        view.setChoiceMode(ListView.CHOICE_MODE_MULTIPLE);
        view.setAdapter(new ArrayAdapter<>(activity,
                android.R.layout.simple_list_item_multiple_choice, labels));
        for (int i = 0; i < list.size(); i++) view.setItemChecked(i, true);
        box.addView(view, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));

        RadioGroup where = new RadioGroup(activity);
        RadioButton usual = new RadioButton(activity);
        usual.setText("Save to " + App.get().places().describe(fallback));
        usual.setId(1);
        where.addView(usual);
        boolean offerHere = here != null && !here.equals(fallback)
                && !Virtual.isVirtual(here);
        if (offerHere) {
            RadioButton current = new RadioButton(activity);
            current.setText("Save here: " + App.get().places().describe(here));
            current.setId(2);
            where.addView(current);
        }
        where.check(1);
        box.addView(where);

        return new AlertDialog.Builder(activity)
                .setCustomTitle(Prompts.heading(activity, sender.alias + " (" + sender.ip + ") wants to send "
                        + list.size() + " file(s), " + Format.size(total)
                        + "\nUntick anything you don't want."))
                .setView(box)
                .setPositiveButton("Accept", (d, w) -> {
                    Set<String> ids = new HashSet<>();
                    for (int i = 0; i < list.size(); i++) {
                        if (view.isItemChecked(i)) ids.add(list.get(i).id);
                    }
                    answer.accept(new Choice(ids, where.getCheckedRadioButtonId() == 2 ? here : fallback));
                })
                .setNegativeButton("Decline", (d, w) -> answer.accept(null));
    }

    @Override public boolean message(Device sender, String text) {
        if (text.length() > MAX_MESSAGE) return false;
        if (!app.visible() && !unattendedAllowed(false) && !provenFavorite(sender)) return false;
        Transfers.Record record = transfers.add(false, sender.alias, sender.fingerprint, sender.ip,
                System.currentTimeMillis());
        record.message = text;
        record.finish(Transfers.State.DONE, null);
        transfers.changed();
        saveHistory();
        Prompts.<Boolean>post((activity, answer) -> messageDialog(activity, sender.alias, text, answer),
                false);
        return true;
    }

    private static AlertDialog.Builder messageDialog(Activity activity, String from, String text,
            java.util.function.Consumer<Boolean> answer) {
        TextView body = new TextView(activity);
        body.setText(text);
        body.setTextSize(16);
        body.setTextIsSelectable(true);
        int pad = Math.round(20 * activity.getResources().getDisplayMetrics().density);
        body.setPadding(pad, 0, pad, 0);
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(body);
        return new AlertDialog.Builder(activity)
                .setTitle("Message from " + from)
                .setView(scroll)
                .setPositiveButton("Close", (d, w) -> answer.accept(true))
                .setNeutralButton("Copy text", (d, w) -> {
                    copyText(activity, text);
                    answer.accept(true);
                });
    }

    public static void copyText(Context context, String text) {
        context.getSystemService(ClipboardManager.class)
                .setPrimaryClip(ClipData.newPlainText("LocalSend", text));
    }

    @Override public void withdrawn() {
        Prompts.Question<Choice> q = pending;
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
        private final Transfers.Record record;
        private final Map<String, Transfers.File> rows;

        Incoming(Fs fs, String root, Jobs.Job job, Transfers.Record record,
                Map<String, Transfers.File> rows) {
            this.fs = fs;
            this.root = root;
            this.job = job;
            this.record = record;
            this.rows = rows;
        }

        @Override public boolean wants(Item file) { return rows.containsKey(file.id); }

        @Override public Progress progress() { return job; }

        @Override public Server.Output open(Item file) throws IOException {
            Transfers.File row = rows.get(file.id);
            if (row == null) throw new IOException("That file was not accepted");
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
            row.state = Transfers.State.ACTIVE;
            return new Server.Output() {
                @Override public void write(byte[] b, int off, int len) throws IOException {
                    sink.write(b, off, len);
                    row.done += len;
                    record.rate.sample(System.currentTimeMillis(), record.done());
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
                    row.state = Transfers.State.DONE;
                }
                @Override public void abort() {
                    sink.abort();
                    row.state = Transfers.State.FAILED;
                }
            };
        }

        @Override public void finished(int received, String problem) {
            record.finish(received == rows.size() ? Transfers.State.DONE
                    : job.isCancelled() ? Transfers.State.CANCELLED : Transfers.State.FAILED, problem);
            transfers.changed();
            saveHistory();
            job.finish("Received " + received + " of " + rows.size() + " file(s)"
                    + (problem == null ? "" : ". " + problem));
            update();
        }
    }

    // ---- Sending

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
        Device found = client.find(host, port, self());
        seen(found);
        return found;
    }

    /** Sends files and folders, all from one storage. */
    public void send(Device peer, Fs fs, List<String> paths) {
        start(peer, fs, job -> {
            Map<Item, String> files = new LinkedHashMap<>();
            for (String path : paths) collect(fs, path, PathUtil.name(path), files, job);
            return files;
        });
    }

    public void sendText(Device peer, String text) {
        app.jobs().runNetwork("Message to " + peer.alias, job -> {
            if (client == null) throw new IOException("LocalSend is not ready");
            Transfers.Record record = record(peer, job);
            record.message = text;
            Item item = Item.message("message", text);
            record.state = Transfers.State.ACTIVE;
            try {
                Client.Offer offer = offer(peer, java.util.Collections.singletonList(item), job);
                if (offer == null) {
                    record.finish(Transfers.State.CANCELLED, null);
                    return "Cancelled";
                }
                // Some receivers ask for the message as a file instead.
                if (offer.tokens.containsKey(item.id)) {
                    client.upload(peer, offer, item, new java.io.ByteArrayInputStream(
                            text.getBytes(java.nio.charset.StandardCharsets.UTF_8)), job);
                }
                record.finish(Transfers.State.DONE, null);
                return "Message sent";
            } catch (IOException e) {
                record.finish(job.isCancelled() ? Transfers.State.CANCELLED : Transfers.State.FAILED,
                        e.getMessage());
                throw e;
            } finally {
                transfers.changed();
                saveHistory();
            }
        });
    }

    /** Tries an unfinished transfer again. */
    public void retry(Transfers.Record old) {
        Device known = peers.get(old.fingerprint);
        control.execute(() -> {
            Device peer = known;
            try {
                if (peer == null) peer = find(old.ip);
                if (!old.fingerprint.isEmpty() && !old.fingerprint.equals(peer.fingerprint)) {
                    throw new IOException("A different device now has that address");
                }
            } catch (IOException e) {
                app.jobs().external("Sending to " + old.peer).finish("Can't reach it. " + e.getMessage());
                return;
            }
            if (!old.message.isEmpty()) {
                sendText(peer, old.message);
                return;
            }
            Fs fs = app.places().fs(old.folder);
            if (fs == null) {
                app.jobs().external("Sending to " + old.peer).finish("The files are no longer available");
                return;
            }
            start(peer, fs, job -> {
                Map<Item, String> files = new LinkedHashMap<>();
                for (Transfers.File f : old.files) {
                    if (f.state == Transfers.State.DONE || f.source == null) continue;
                    Entry now = fs.stat(f.source);
                    if (now == null) throw new IOException("No longer exists: " + f.name);
                    files.put(new Item("f" + files.size(), f.name, now.size, now.modified, null), f.source);
                }
                return files;
            });
        });
    }

    private interface Gather {
        Map<Item, String> files(Progress progress) throws IOException;
    }

    private Transfers.Record record(Device peer, Jobs.Job job) {
        Transfers.Record r = transfers.add(true, peer.alias, peer.fingerprint, peer.ip,
                System.currentTimeMillis());
        r.cancel = job::cancel;
        return r;
    }

    /** Returns null if the person gave up on entering a PIN. */
    private Client.Offer offer(Device peer, List<Item> list, Jobs.Job job) throws IOException {
        job.setCurrent("Waiting for " + peer.alias + " to accept");
        String pin = null;
        while (true) {
            try {
                return client.offer(peer, self(), list, pin, job);
            } catch (Client.PinRequired e) {
                pin = askPin(peer.alias, job);
                if (pin == null) return null;
            }
        }
    }

    private void start(Device peer, Fs fs, Gather gather) {
        app.jobs().runNetwork("Sending to " + peer.alias, job -> {
            if (client == null) throw new IOException("LocalSend is not ready");
            Transfers.Record record = record(peer, job);
            record.folder = fs.id();
            try {
                Map<Item, String> files = gather.files(job);
                if (files.isEmpty()) {
                    record.finish(Transfers.State.FAILED, "There were no files to send");
                    return "There are no files to send (empty folders can't be sent)";
                }
                List<Item> list = new ArrayList<>(files.keySet());
                Map<Item, Transfers.File> rows = new LinkedHashMap<>();
                for (Item f : list) {
                    Transfers.File row = new Transfers.File(f.name, f.size, files.get(f));
                    rows.put(f, row);
                    record.files.add(row);
                }
                transfers.changed();
                Client.Offer offer = offer(peer, list, job);
                if (offer == null) {
                    record.finish(Transfers.State.CANCELLED, null);
                    return "Cancelled";
                }
                long total = 0;
                for (Item f : list) {
                    if (offer.tokens.containsKey(f.id)) total += f.size;
                    else rows.get(f).state = Transfers.State.DECLINED;
                }
                job.setTotal(total);
                record.state = Transfers.State.ACTIVE;
                transfers.changed();
                int sent = 0;
                boolean complete = false;
                try {
                    for (Item f : list) {
                        if (!offer.tokens.containsKey(f.id)) continue;
                        job.check();
                        job.setCurrent(f.name);
                        Transfers.File row = rows.get(f);
                        row.state = Transfers.State.ACTIVE;
                        try (InputStream in = counting(fs.openRead(files.get(f)), record, row)) {
                            client.upload(peer, offer, f, in, job);
                        }
                        row.state = Transfers.State.DONE;
                        sent++;
                    }
                    complete = true;
                } finally {
                    if (!complete) client.cancel(peer, offer.sessionId);
                }
                record.finish(Transfers.State.DONE, null);
                return "Sent " + sent + " of " + list.size() + " file(s)";
            } catch (IOException | RuntimeException e) {
                record.finish(job.isCancelled() ? Transfers.State.CANCELLED : Transfers.State.FAILED,
                        e.getMessage());
                throw e;
            } finally {
                transfers.changed();
                saveHistory();
            }
        });
    }

    private static InputStream counting(InputStream in, Transfers.Record record, Transfers.File row) {
        return new FilterInputStream(in) {
            @Override public int read(byte[] b, int off, int len) throws IOException {
                int n = super.read(b, off, len);
                if (n > 0) {
                    row.done += n;
                    record.rate.sample(System.currentTimeMillis(), record.done());
                }
                return n;
            }
        };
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
