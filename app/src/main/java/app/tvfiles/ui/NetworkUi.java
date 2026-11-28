package app.tvfiles.ui;

import android.app.AlertDialog;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.util.Log;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;
import app.tvfiles.App;
import app.tvfiles.Settings;
import app.tvfiles.core.Loc;
import app.tvfiles.core.Progress;
import app.tvfiles.net.NetBios;
import app.tvfiles.net.Scanner;
import app.tvfiles.smb.ShareList;
import app.tvfiles.smb.SmbFs;
import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.UUID;
import java.util.function.BiConsumer;

/** Finding computers, choosing their shared folders, and editing saved shares. */
final class NetworkUi {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private NetworkUi() {}

    /** A computer in the list: one already added, or one the search has found. */
    private static final class Computer {
        String address;
        String name = "";
        boolean added, answered, blocked;

        String label(boolean searching) {
            StringBuilder b = new StringBuilder(name.isEmpty() ? address : name + "   (" + address + ")");
            if (blocked && !answered) b.append("   — file sharing is closed");
            else if (added) b.append(answered ? "   — added" : searching ? "   — added, looking…"
                    : "   — added, not answering");
            return b.toString();
        }
    }

    /** The entry for a computer, matched by its address or its network name. */
    private static Computer computer(List<Computer> list, String address, String name) {
        for (Computer c : list) {
            if (c.address.equalsIgnoreCase(address) || NetBios.same(c.name, name)) return c;
        }
        Computer c = new Computer();
        c.address = address;
        list.add(c);
        return c;
    }

    /**
     * Lists computers: those already added straight away, then others as they are found by
     * trying addresses, by asking the whole network and by their announcements.
     */
    static void find(MainActivity host) {
        LinearLayout box = new LinearLayout(host);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = Ui.dp(host, 20);
        TextView status = new TextView(host);
        status.setPadding(pad, 0, pad, pad / 2);
        status.setTextSize(13);
        box.addView(status);
        ListView view = new ListView(host);
        ArrayAdapter<String> adapter = new ArrayAdapter<>(host, android.R.layout.simple_list_item_1);
        view.setAdapter(adapter);
        box.addView(view, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));

        List<Computer> computers = new ArrayList<>();
        for (Settings.Share saved : App.get().settings().shares()) {
            Computer c = computer(computers, saved.host, saved.computer);
            c.added = true;
            if (c.name.isEmpty()) c.name = saved.computer;
        }
        Progress progress = new Progress();
        int[] searching = {2};
        Runnable refresh = () -> {
            int at = view.getSelectedItemPosition();
            adapter.setNotifyOnChange(false);
            adapter.clear();
            for (Computer c : computers) adapter.add(c.label(searching[0] > 0));
            adapter.notifyDataSetChanged();
            if (at >= 0 && view.hasFocus()) view.setSelection(at);
            int answering = 0;
            boolean closed = false;
            for (Computer c : computers) {
                if (c.answered) answering++;
                closed |= c.blocked && !c.answered;
            }
            String text = (searching[0] > 0 ? "Searching… " : "Search finished. ")
                    + (answering == 0 ? "" : answering + (answering == 1 ? " computer" : " computers")
                    + " found.");
            if (closed) {
                text += "\nA computer with file sharing closed needs its network set to Private and "
                        + "File and printer sharing turned on.";
            } else if (answering == 0 && searching[0] == 0) {
                text += "Check that the computer is awake, on this network, set to a Private network "
                        + "and has File and printer sharing on. Or enter its address.";
            }
            status.setText(text);
        };

        AlertDialog dialog = new AlertDialog.Builder(host)
                .setTitle("Computers on this network")
                .setView(box)
                .setPositiveButton("Enter address", (d, w) -> Ui.input(host,
                        "Computer's IP address or name", "", address -> {
                            if (!address.isEmpty()) connect(host, clean(address), "");
                        }))
                .setNeutralButton("Search again", (d, w) -> find(host))
                .setNegativeButton("Close", null)
                .create();
        view.setOnItemClickListener((parent, item, position, id) -> {
            if (position >= computers.size()) return;
            Computer c = computers.get(position);
            dialog.dismiss();
            connect(host, c.address, c.name);
        });

        // Called on any thread with each computer a search comes across.
        BiConsumer<String, String> found = (address, name) -> MAIN.post(() -> {
            if (progress.isCancelled()) return;
            Computer c = computer(computers, address, name);
            // An added computer that has moved is listed at its new address.
            c.address = address;
            if (name != null && !name.isEmpty()) c.name = name;
            c.answered = true;
            refresh.run();
        });
        BiConsumer<String, String> blocked = (address, name) -> MAIN.post(() -> {
            if (progress.isCancelled()) return;
            Computer c = computer(computers, address, name);
            if (c.name.isEmpty() && name != null) c.name = name;
            c.blocked = true;
            refresh.run();
        });

        NsdManager nsd = host.getSystemService(NsdManager.class);
        NsdManager.DiscoveryListener listener = announcements(nsd, found::accept);
        WifiManager wifi = host.getApplicationContext().getSystemService(WifiManager.class);
        WifiManager.MulticastLock multicast = wifi == null ? null : wifi.createMulticastLock("tvfiles-find");
        if (multicast != null) {
            multicast.setReferenceCounted(false);
            multicast.acquire();
        }
        dialog.setOnDismissListener(d -> {
            progress.cancel();
            if (multicast != null && multicast.isHeld()) multicast.release();
            if (nsd != null) {
                try {
                    nsd.stopServiceDiscovery(listener);
                } catch (IllegalArgumentException ignored) {
                    // It never started.
                }
            }
        });
        dialog.show();
        refresh.run();
        if (nsd != null) {
            try {
                nsd.discoverServices("_smb._tcp", NsdManager.PROTOCOL_DNS_SD, listener);
            } catch (RuntimeException e) {
                Log.w("TVFiles", "Announcement search", e);
            }
        }
        Runnable finished = () -> MAIN.post(() -> {
            searching[0]--;
            if (!progress.isCancelled()) refresh.run();
        });
        new Thread(() -> {
            Scanner.scan(Scanner.targets(), Scanner.SMB_PORT, progress, found);
            finished.run();
        }, "find-computers").start();
        new Thread(() -> {
            Scanner.announced(Scanner.targets(), Scanner.SMB_PORT, progress, found, blocked);
            finished.run();
        }, "ask-computers").start();
    }

    private interface Found {
        void computer(String address, String name);
    }

    /** Listens for computers that announce file sharing, resolving them one at a time. */
    private static NsdManager.DiscoveryListener announcements(NsdManager nsd, Found found) {
        Deque<NsdServiceInfo> waiting = new ArrayDeque<>();
        boolean[] busy = new boolean[1];
        Runnable[] next = new Runnable[1];
        next[0] = () -> {
            if (busy[0] || waiting.isEmpty()) return;
            busy[0] = true;
            try {
                resolve(nsd, waiting.poll(), found, () -> MAIN.post(() -> {
                    busy[0] = false;
                    next[0].run();
                }));
            } catch (RuntimeException e) {
                busy[0] = false;
            }
        };
        return new NsdManager.DiscoveryListener() {
            @Override public void onStartDiscoveryFailed(String type, int error) { }
            @Override public void onStopDiscoveryFailed(String type, int error) { }
            @Override public void onDiscoveryStarted(String type) { }
            @Override public void onDiscoveryStopped(String type) { }
            @Override public void onServiceLost(NsdServiceInfo info) { }
            @Override public void onServiceFound(NsdServiceInfo info) {
                MAIN.post(() -> {
                    waiting.add(info);
                    next[0].run();
                });
            }
        };
    }

    @SuppressWarnings("deprecation")
    private static void resolve(NsdManager nsd, NsdServiceInfo service, Found found, Runnable done) {
        nsd.resolveService(service, new NsdManager.ResolveListener() {
            @Override public void onResolveFailed(NsdServiceInfo info, int error) { done.run(); }
            @Override public void onServiceResolved(NsdServiceInfo info) {
                InetAddress address = info.getHost();
                if (address instanceof Inet4Address) {
                    found.computer(address.getHostAddress(), info.getServiceName());
                }
                done.run();
            }
        });
    }

    private static String clean(String address) {
        return address.trim().replace("smb://", "").replace("\\", "/").replaceAll("^/+|/+$", "");
    }

    private static final class Account {
        final String user, password, domain;

        Account(String user, String password, String domain) {
            this.user = user;
            this.password = password;
            this.domain = domain;
        }
    }

    /**
     * Goes to a computer's shared folders. The account already saved for that computer is used
     * without asking; otherwise the sign-in box comes first.
     */
    private static void connect(MainActivity host, String address, String computer) {
        List<Settings.Share> saved = App.get().settings().shares();
        // Another computer's account is only offered in the box, never sent unasked.
        Settings.Share last = new Settings.Share();
        Settings.Share own = null;
        for (Settings.Share s : saved) {
            if (!s.user.isEmpty()) last = s;
        }
        for (Settings.Share s : saved) {
            if (s.host.equalsIgnoreCase(address) || NetBios.same(s.computer, computer)) own = s;
        }
        if (own != null) {
            listShares(host, address, computer, new Account(own.user, own.password, own.domain));
        } else {
            signIn(host, address, computer, new Account(last.user, last.password, last.domain));
        }
    }

    private static void signIn(MainActivity host, String address, String computer, Account old) {
        LinearLayout form = form(host);
        EditText user = Ui.field(host, "User name (empty for guest)", old.user);
        EditText password = Ui.field(host, "Password", old.password);
        password.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        EditText domain = Ui.field(host, "Domain (usually empty)", old.domain);
        form.addView(user);
        form.addView(password);
        form.addView(domain);
        new AlertDialog.Builder(host)
                .setTitle("Sign in to " + (computer.isEmpty() ? address : computer))
                .setView(scroll(host, form))
                .setPositiveButton("Connect", (d, w) -> listShares(host, address, computer,
                        new Account(user.getText().toString().trim(), password.getText().toString(),
                                domain.getText().toString().trim())))
                .setNegativeButton("Cancel", null)
                .show();
    }

    private interface Work<T> {
        T run() throws IOException;
    }

    private interface Done<T> {
        void accept(T result, String problem);
    }

    /** Does network work behind a waiting box that can be cancelled. */
    private static <T> void await(MainActivity host, String message, Work<T> work, Done<T> done) {
        Progress progress = new Progress();
        AlertDialog waiting = new AlertDialog.Builder(host)
                .setMessage(message)
                .setNegativeButton("Cancel", null)
                .setOnDismissListener(d -> progress.cancel())
                .show();
        new Thread(() -> {
            T result = null;
            String error = null;
            try {
                result = work.run();
            } catch (IOException | RuntimeException | LinkageError e) {
                error = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            }
            T value = result;
            String problem = error;
            MAIN.post(() -> {
                if (progress.isCancelled() || host.isDestroyed()) return;
                waiting.dismiss();
                done.accept(value, problem);
            });
        }, "network-share").start();
    }

    private static void listShares(MainActivity host, String address, String computer, Account account) {
        String[] name = {computer};
        NetworkUi.<List<String>>await(host,
                "Asking " + (computer.isEmpty() ? address : computer) + " for its shared folders…",
                () -> {
                    List<String> shares = ShareList.of(SmbFs.hostName(address), SmbFs.port(address),
                            account.user, account.password, account.domain);
                    // The network name finds the computer again if its address changes.
                    String netbios = NetBios.name(InetAddress.getByName(SmbFs.hostName(address)),
                            NetBios.PORT, 800);
                    if (netbios != null) name[0] = netbios;
                    return shares;
                },
                (shares, problem) -> {
                    if (shares != null && !shares.isEmpty()) {
                        choose(host, address, name[0], account, shares);
                        return;
                    }
                    new AlertDialog.Builder(host)
                            .setTitle(shares == null ? "Couldn't list shared folders" : "No shared folders")
                            .setMessage(shares == null ? problem : "Share a folder on that computer "
                                    + "(right-click it › Properties › Sharing), then try again.")
                            .setPositiveButton("Sign in again", (d, w) ->
                                    signIn(host, address, name[0], account))
                            .setNeutralButton("Type share name", (d, w) -> {
                                Settings.Share s = new Settings.Share();
                                s.host = address;
                                s.computer = name[0];
                                s.user = account.user;
                                s.password = account.password;
                                s.domain = account.domain;
                                form(host, s, true);
                            })
                            .setNegativeButton("Cancel", null)
                            .show();
                });
    }

    /** The saved share for a folder of a computer, or null. */
    private static Settings.Share saved(List<Settings.Share> all, String address, String computer,
            String folder) {
        for (Settings.Share s : all) {
            if (s.share.equalsIgnoreCase(folder)
                    && (s.host.equalsIgnoreCase(address) || NetBios.same(s.computer, computer))) {
                return s;
            }
        }
        return null;
    }

    /** One press on a folder opens it. */
    private static void choose(MainActivity host, String address, String computer, Account account,
            List<String> names) {
        List<Settings.Share> all = App.get().settings().shares();
        String[] labels = new String[names.size()];
        for (int i = 0; i < labels.length; i++) {
            boolean added = saved(all, address, computer, names.get(i)) != null;
            labels[i] = names.get(i) + (added ? "   ✓ added" : "");
        }
        new AlertDialog.Builder(host)
                .setTitle("Open a shared folder on " + (computer.isEmpty() ? address : computer))
                .setItems(labels, (d, i) -> check(host, address, computer, account, names, names.get(i)))
                .setPositiveButton("Add all", (d, w) -> add(host, address, computer, account, names))
                .setNeutralButton("Other account", (d, w) -> signIn(host, address, computer, account))
                .setNegativeButton("Cancel", null)
                .show();
    }

    /** Makes sure a folder can really be opened before adding it, and says why if not. */
    private static void check(MainActivity host, String address, String computer, Account account,
            List<String> names, String folder) {
        NetworkUi.<Boolean>await(host, "Opening " + folder + "…",
                () -> {
                    SmbFs fs = new SmbFs("check", address, folder, account.user, account.password,
                            account.domain, null);
                    try {
                        fs.list("/");
                        return true;
                    } finally {
                        fs.close();
                    }
                },
                (ok, problem) -> {
                    List<String> one = java.util.Collections.singletonList(folder);
                    if (ok != null) {
                        add(host, address, computer, account, one);
                        return;
                    }
                    new AlertDialog.Builder(host)
                            .setTitle("Couldn't open " + folder)
                            .setMessage(problem)
                            .setPositiveButton("Back", (d, w) ->
                                    choose(host, address, computer, account, names))
                            .setNeutralButton("Add anyway", (d, w) ->
                                    add(host, address, computer, account, one))
                            .setNegativeButton("Cancel", null)
                            .show();
                });
    }

    /** Saves folders to the sidebar and opens the first. */
    private static void add(MainActivity host, String address, String computer, Account account,
            List<String> folders) {
        List<Settings.Share> all = App.get().settings().shares();
        List<String> added = new ArrayList<>();
        for (String folder : folders) {
            Settings.Share s = new Settings.Share();
            s.id = "smb-" + UUID.randomUUID();
            // Adding a folder again updates its account and keeps tabs on it working.
            Settings.Share old = saved(all, address, computer, folder);
            if (old != null) {
                s.id = old.id;
                s.name = old.name;
                all.remove(old);
            }
            s.host = address;
            s.share = folder;
            s.user = account.user;
            s.password = account.password;
            s.domain = account.domain;
            s.computer = computer;
            if (s.name.isEmpty() && !computer.isEmpty()) s.name = folder + " on " + computer;
            all.add(s);
            added.add(s.id);
        }
        if (save(host, all, added)) open(host, added.get(0));
    }

    private static boolean save(MainActivity host, List<Settings.Share> all, List<String> changed) {
        try {
            App.get().settings().setShares(all);
        } catch (Exception e) {
            Ui.message(host, "Not saved", String.valueOf(e.getMessage()));
            return false;
        }
        for (String id : changed) App.get().places().forget(id);
        host.applySettings();
        return true;
    }

    private static void open(MainActivity host, String id) {
        PaneView pane = host.activePane();
        pane.navigate(new Loc(id, "/"), null);
        pane.files.requestFocus();
    }

    private static LinearLayout form(MainActivity host) {
        LinearLayout form = new LinearLayout(host);
        form.setOrientation(LinearLayout.VERTICAL);
        int pad = Ui.dp(host, 20);
        form.setPadding(pad, 0, pad, 0);
        return form;
    }

    private static ScrollView scroll(MainActivity host, LinearLayout form) {
        ScrollView scroll = new ScrollView(host);
        scroll.addView(form);
        return scroll;
    }

    /** Adds a share by typing its details, or edits a saved one. */
    static void edit(MainActivity host, Settings.Share existing) {
        form(host, existing == null ? new Settings.Share() : existing, existing == null);
    }

    private static void form(MainActivity host, Settings.Share old, boolean adding) {
        LinearLayout form = form(host);
        EditText server = Ui.field(host, "Server (IP address or name)", old.host);
        EditText share = Ui.field(host, "Share name", old.share);
        EditText user = Ui.field(host, "User name (empty for guest)", old.user);
        EditText password = Ui.field(host, "Password", old.password);
        password.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        EditText domain = Ui.field(host, "Domain (usually empty)", old.domain);
        EditText name = Ui.field(host, "Display name (optional)", old.name);
        for (EditText field : new EditText[] {server, share, user, password, domain, name}) form.addView(field);
        new AlertDialog.Builder(host)
                .setTitle(adding ? "Add network share" : "Edit network share")
                .setView(scroll(host, form))
                .setPositiveButton("Save", (d, w) -> {
                    Settings.Share s = new Settings.Share();
                    s.id = old.id == null ? "smb-" + UUID.randomUUID() : old.id;
                    s.host = clean(server.getText().toString());
                    s.share = share.getText().toString().trim().replace("\\", "/").replaceAll("^/+|/+$", "");
                    s.user = user.getText().toString().trim();
                    s.password = password.getText().toString();
                    s.domain = domain.getText().toString().trim();
                    s.name = name.getText().toString().trim();
                    s.computer = s.host.equals(old.host) ? old.computer : "";
                    if (s.host.isEmpty() || s.share.isEmpty() || s.host.contains("/") || s.share.contains("/")) {
                        Ui.message(host, "Not saved", "Enter a server and a single share name, "
                                + "for example 192.168.1.10 and Media.");
                        return;
                    }
                    List<Settings.Share> all = App.get().settings().shares();
                    all.removeIf(x -> x.id.equals(s.id));
                    all.add(s);
                    List<String> changed = new ArrayList<>();
                    changed.add(s.id);
                    if (save(host, all, changed)) {
                        open(host, s.id);
                        if (s.computer.isEmpty()) learnName(s.id, s.host);
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    /** Looks up a typed computer's network name in the background. */
    private static void learnName(String id, String address) {
        new Thread(() -> {
            try {
                String name = NetBios.name(InetAddress.getByName(SmbFs.hostName(address)), NetBios.PORT, 800);
                if (name == null) return;
                MAIN.post(() -> {
                    List<Settings.Share> all = App.get().settings().shares();
                    for (Settings.Share s : all) {
                        if (s.id.equals(id) && s.host.equals(address)) s.computer = name;
                    }
                    try {
                        App.get().settings().setShares(all);
                        App.get().places().forget(id);
                    } catch (Exception e) {
                        Log.w("TVFiles", "Saving the computer name", e);
                    }
                });
            } catch (IOException | RuntimeException e) {
                Log.w("TVFiles", "Computer name", e);
            }
        }, "computer-name").start();
    }

    static void remove(MainActivity host, Settings.Share share) {
        Ui.confirm(host, "Remove " + share.label() + "? Files on the share are not touched.", "Remove", () -> {
            List<Settings.Share> all = App.get().settings().shares();
            all.removeIf(x -> x.id.equals(share.id));
            if (save(host, all, java.util.Collections.singletonList(share.id))) host.reloadBoth();
        });
    }
}
