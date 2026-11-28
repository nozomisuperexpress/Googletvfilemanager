package app.tvfiles.ui;

import android.app.AlertDialog;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Finding computers, choosing their shared folders, and editing saved shares. */
final class NetworkUi {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private NetworkUi() {}

    /** Lists computers as they are found, by searching the network and by their announcements. */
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

        /* Address to name; the name is empty if the computer didn't say. */
        Map<String, String> found = new LinkedHashMap<>();
        List<String> shown = new ArrayList<>();
        Progress progress = new Progress();
        boolean[] searching = {true};
        Runnable refresh = () -> {
            adapter.clear();
            shown.clear();
            for (Map.Entry<String, String> e : found.entrySet()) {
                shown.add(e.getKey());
                adapter.add(e.getValue().isEmpty() ? e.getKey() : e.getValue() + "   (" + e.getKey() + ")");
            }
            status.setText((searching[0] ? "Searching… " : "Search finished. ")
                    + (found.isEmpty() ? "A computer must be awake, have file sharing turned on, allow it "
                    + "through its firewall and be on this network."
                    : found.size() + " computer(s) found."));
        };

        AlertDialog dialog = new AlertDialog.Builder(host)
                .setTitle("Computers on this network")
                .setView(box)
                .setPositiveButton("Enter address", (d, w) -> Ui.input(host,
                        "Computer's IP address or name", "", address -> {
                            if (!address.isEmpty()) signIn(host, clean(address), "");
                        }))
                .setNeutralButton("Search again", (d, w) -> find(host))
                .setNegativeButton("Close", null)
                .create();
        view.setOnItemClickListener((parent, item, position, id) -> {
            if (position >= shown.size()) return;
            String address = shown.get(position);
            dialog.dismiss();
            signIn(host, address, found.get(address));
        });

        NsdManager nsd = host.getSystemService(NsdManager.class);
        NsdManager.DiscoveryListener listener = announcements(nsd, (address, name) -> MAIN.post(() -> {
            if (progress.isCancelled()) return;
            String old = found.get(address);
            if (old == null || old.isEmpty()) {
                found.put(address, name);
                refresh.run();
            }
        }));
        dialog.setOnDismissListener(d -> {
            progress.cancel();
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
        new Thread(() -> {
            Scanner.scan(Scanner.targets(), Scanner.SMB_PORT, progress, (address, name) -> MAIN.post(() -> {
                if (progress.isCancelled()) return;
                if (name != null || !found.containsKey(address)) found.put(address, name == null ? "" : name);
                refresh.run();
            }));
            MAIN.post(() -> {
                searching[0] = false;
                if (!progress.isCancelled()) refresh.run();
            });
        }, "find-computers").start();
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

    /** Asks for the account, then for the computer's shared folders. */
    private static void signIn(MainActivity host, String address, String computer) {
        List<Settings.Share> saved = App.get().settings().shares();
        // The same account is usually right for another folder or computer.
        Settings.Share last = new Settings.Share();
        for (Settings.Share s : saved) {
            if (!s.user.isEmpty()) last = s;
        }
        for (Settings.Share s : saved) {
            if (s.host.equals(address)) last = s;
        }
        signIn(host, address, computer, last.user, last.password, last.domain);
    }

    private static void signIn(MainActivity host, String address, String computer, String oldUser,
            String oldPassword, String oldDomain) {
        LinearLayout form = form(host);
        EditText user = Ui.field(host, "User name (empty for guest)", oldUser);
        EditText password = Ui.field(host, "Password", oldPassword);
        password.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        EditText domain = Ui.field(host, "Domain (usually empty)", oldDomain);
        form.addView(user);
        form.addView(password);
        form.addView(domain);
        new AlertDialog.Builder(host)
                .setTitle("Sign in to " + (computer.isEmpty() ? address : computer))
                .setView(scroll(host, form))
                .setPositiveButton("Connect", (d, w) -> listShares(host, address, computer,
                        user.getText().toString().trim(), password.getText().toString(),
                        domain.getText().toString().trim()))
                .setNegativeButton("Cancel", null)
                .show();
    }

    private static void listShares(MainActivity host, String address, String computer, String user,
            String password, String domain) {
        Progress progress = new Progress();
        AlertDialog waiting = new AlertDialog.Builder(host)
                .setMessage("Asking " + (computer.isEmpty() ? address : computer) + " for its shared folders…")
                .setNegativeButton("Cancel", null)
                .setOnDismissListener(d -> progress.cancel())
                .show();
        new Thread(() -> {
            List<String> shares = null;
            String error = null;
            String name = computer;
            try {
                shares = ShareList.of(SmbFs.hostName(address), SmbFs.port(address), user, password, domain);
                // The network name finds the computer again if its address changes.
                String netbios = NetBios.name(InetAddress.getByName(SmbFs.hostName(address)), NetBios.PORT, 800);
                if (netbios != null) name = netbios;
            } catch (IOException | RuntimeException | LinkageError e) {
                error = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            }
            List<String> result = shares;
            String problem = error;
            String known = name;
            MAIN.post(() -> {
                if (progress.isCancelled() || host.isDestroyed()) return;
                waiting.dismiss();
                if (result != null && !result.isEmpty()) {
                    choose(host, address, known, user, password, domain, result);
                    return;
                }
                new AlertDialog.Builder(host)
                        .setTitle(result == null ? "Couldn't list shared folders" : "No shared folders")
                        .setMessage(result == null ? problem
                                : "Share a folder on that computer, then try again.")
                        .setPositiveButton("Try again", (d, w) ->
                                signIn(host, address, known, user, password, domain))
                        .setNeutralButton("Type share name", (d, w) -> {
                            Settings.Share s = new Settings.Share();
                            s.host = address;
                            s.computer = known;
                            s.user = user;
                            s.password = password;
                            s.domain = domain;
                            form(host, s, true);
                        })
                        .setNegativeButton("Cancel", null)
                        .show();
            });
        }, "list-shares").start();
    }

    private static void choose(MainActivity host, String address, String computer, String user,
            String password, String domain, List<String> names) {
        String[] labels = names.toArray(new String[0]);
        boolean[] checked = new boolean[labels.length];
        if (labels.length == 1) checked[0] = true;
        new AlertDialog.Builder(host)
                .setTitle("Choose folders to add")
                .setMultiChoiceItems(labels, checked, (d, i, on) -> checked[i] = on)
                .setPositiveButton("Add", (d, w) -> {
                    List<Settings.Share> all = App.get().settings().shares();
                    List<String> added = new ArrayList<>();
                    for (int i = 0; i < labels.length; i++) {
                        if (!checked[i]) continue;
                        Settings.Share s = new Settings.Share();
                        s.id = "smb-" + UUID.randomUUID();
                        // Adding a folder again updates its account and keeps tabs on it working.
                        for (Settings.Share x : all) {
                            if (x.host.equalsIgnoreCase(address) && x.share.equalsIgnoreCase(labels[i])) {
                                s.id = x.id;
                                s.name = x.name;
                            }
                        }
                        s.host = address;
                        s.share = labels[i];
                        s.user = user;
                        s.password = password;
                        s.domain = domain;
                        s.computer = computer;
                        if (s.name.isEmpty() && !computer.isEmpty()) s.name = labels[i] + " on " + computer;
                        String id = s.id;
                        all.removeIf(x -> x.id.equals(id));
                        all.add(s);
                        added.add(id);
                    }
                    if (added.isEmpty()) Ui.toast(host, "No folder was ticked");
                    else if (save(host, all, added)) open(host, added.get(0));
                })
                .setNegativeButton("Cancel", null)
                .show();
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
