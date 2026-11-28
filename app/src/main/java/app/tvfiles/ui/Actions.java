package app.tvfiles.ui;

import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import app.tvfiles.App;
import app.tvfiles.FilesProvider;
import app.tvfiles.Jobs;
import app.tvfiles.LocalShare;
import app.tvfiles.Places;
import app.tvfiles.Prompts;
import app.tvfiles.Settings;
import app.tvfiles.archive.Extractor;
import app.tvfiles.core.Conflicts;
import app.tvfiles.core.Entry;
import app.tvfiles.core.Format;
import app.tvfiles.core.Fs;
import app.tvfiles.core.Loc;
import app.tvfiles.core.LocalFs;
import app.tvfiles.core.PathUtil;
import app.tvfiles.core.Progress;
import app.tvfiles.core.Sorter;
import app.tvfiles.core.Transfer;
import app.tvfiles.core.Trash;
import app.tvfiles.core.Tree;
import app.tvfiles.localsend.Device;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Everything the menus can do. */
final class Actions {
    private static final ExecutorService QUICK = Executors.newCachedThreadPool();

    private interface Task {
        void run() throws Exception;
    }

    private final MainActivity host;
    private final Handler main = new Handler(Looper.getMainLooper());

    Actions(MainActivity host) { this.host = host; }

    private static App app() { return App.get(); }
    private static Places places() { return App.get().places(); }
    private static Settings settings() { return App.get().settings(); }

    /** Runs a short storage operation off the UI thread, then refreshes. */
    private void quick(Task task, Runnable after) {
        QUICK.execute(() -> {
            try {
                task.run();
                main.post(() -> {
                    if (host.isDestroyed()) return;
                    host.reloadBoth();
                    if (after != null) after.run();
                });
            } catch (Exception | LinkageError e) {
                main.post(() -> {
                    if (host.isDestroyed()) return;
                    host.reloadBoth();
                    Ui.message(host, "That didn't work", String.valueOf(e.getMessage()));
                });
            }
        });
    }

    private Fs fs(Loc loc) {
        Fs fs = places().fs(loc.fs);
        if (fs == null) Ui.toast(host, "That network share is no longer saved");
        return fs;
    }

    private static List<String> names(List<Entry> entries) {
        List<String> out = new ArrayList<>();
        for (Entry e : entries) out.add(e.name);
        return out;
    }

    private static String describe(List<String> names) {
        return names.size() == 1 ? names.get(0) : names.size() + " items";
    }

    // ---- Opening

    void open(PaneView pane, Entry entry) {
        Loc folder = pane.tab().loc;
        Loc loc = folder.child(entry.name);
        if (entry.dir) {
            pane.navigate(loc, null);
        } else if (Format.isImage(entry.name)) {
            Fs fs = fs(loc);
            if (fs == null) return;
            List<String> paths = new ArrayList<>();
            for (Entry e : pane.tab().selection.items()) {
                if (!e.dir && Format.isImage(e.name)) paths.add(folder.child(e.name).path);
            }
            ImageViewerActivity.show(host, fs, paths, paths.indexOf(loc.path));
        } else if (Format.isArchive(entry.name)) {
            List<String> one = new ArrayList<>();
            one.add(entry.name);
            Loc other = host.other(pane).tab().loc;
            new Ui.Menu()
                    .add("Extract here", () -> extract(folder, one, folder, false))
                    .add("Extract to a new folder", () -> extract(folder, one, folder, true))
                    .add("Extract to other pane (" + places().title(other) + ")",
                            () -> extract(folder, one, other, false))
                    .add("Open with another app", () -> external(loc, true))
                    .show(host, entry.name);
        } else {
            external(loc, false);
        }
    }

    private void external(Loc loc, boolean choose) {
        String type = FilesProvider.mime(PathUtil.name(loc.path));
        if (type.equals("application/octet-stream")) type = "*/*";
        Uri uri = FilesProvider.uri(loc);
        Intent view = new Intent(Intent.ACTION_VIEW).setDataAndType(uri, type)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            host.startActivity(choose ? Intent.createChooser(view, "Open with") : view);
        } catch (ActivityNotFoundException | SecurityException e) {
            Ui.toast(host, "No app on this TV can open this file");
        }
    }

    // ---- Menus

    void menu(PaneView pane, boolean background) {
        Tab tab = pane.tab();
        Loc folder = tab.loc;
        List<Entry> targets = background ? new ArrayList<>() : tab.selection.targets();
        Ui.Menu m = new Ui.Menu();
        String title = places().title(folder);
        if (!targets.isEmpty()) {
            List<String> names = names(targets);
            title = describe(names);
            Entry first = targets.get(0);
            if (targets.size() == 1) {
                m.add("Open", () -> open(pane, first));
                if (!first.dir) m.add("Open with…", () -> external(folder.child(first.name), true));
            }
            Loc other = host.other(pane).tab().loc;
            m.add("Copy to other pane", () -> transfer(folder, names, other, false));
            m.add("Move to other pane", () -> transfer(folder, names, other, true));
            List<String> archives = new ArrayList<>();
            for (Entry e : targets) if (!e.dir && Format.isArchive(e.name)) archives.add(e.name);
            if (!archives.isEmpty()) {
                m.add("Extract here", () -> extract(folder, archives, folder, false));
                m.add("Extract to a new folder", () -> extract(folder, archives, folder, true));
                m.add("Extract to other pane", () -> extract(folder, archives, other, false));
            }
            m.add("Send with LocalSend", () -> send(folder, names));
            m.add("Select / unselect (multi-select)", () -> {
                tab.selection.toggle(tab.selection.cursor());
                pane.updateStatus();
                pane.files.invalidate();
            });
            if (targets.size() == 1) m.add("Rename", () -> rename(pane, first));
            m.add("Delete", () -> delete(pane, targets, false));
        }
        m.add("New folder", () -> newFolder(pane));
        m.add("Select all", () -> {
            tab.selection.selectAll();
            pane.updateStatus();
            pane.files.invalidate();
        });
        m.add("Sort…", () -> sortMenu(pane));
        m.add("View…", () -> viewMenu(pane));
        m.add("New tab", pane::newTab);
        m.add("Show this folder in other pane", () -> host.other(pane).navigate(folder, null));
        m.add("Refresh", pane::reload);
        m.show(host, title);
    }

    void sortMenu(PaneView pane) {
        Tab t = pane.tab();
        Ui.Menu m = new Ui.Menu();
        for (Sorter.Key key : Sorter.Key.values()) {
            String mark = key == t.sort ? (t.ascending ? "  ↑" : "  ↓") : "";
            m.add(PaneView.label(key) + mark, () -> pane.sortBy(key));
        }
        m.add("Reverse order", () -> pane.sortBy(t.sort));
        m.show(host, "Sort by");
    }

    void viewMenu(PaneView pane) {
        Tab t = pane.tab();
        new Ui.Menu()
                .add(t.grid ? "Switch to details view" : "Switch to icon view", pane::toggleView)
                .add("Larger icons", () -> {
                    pane.resize(1);
                    viewMenu(pane);
                })
                .add("Smaller icons", () -> {
                    pane.resize(-1);
                    viewMenu(pane);
                })
                .add(settings().showHidden() ? "Hide hidden files" : "Show hidden files", this::toggleHidden)
                .show(host, "View  •  icon size " + t.iconDp);
    }

    private void toggleHidden() {
        settings().setShowHidden(!settings().showHidden());
        host.refreshBoth();
    }

    void tabMenu(PaneView pane, int index) {
        Ui.Menu m = new Ui.Menu();
        m.add("New tab", () -> {
            if (index != pane.currentTab()) pane.select(index);
            pane.newTab();
        });
        if (pane.tabCount() > 1) m.add("Close tab", () -> pane.close(index));
        m.show(host, places().title(pane.tabLoc(index)));
    }

    // ---- File operations

    private static String askPassword(String archive, boolean wrong, Progress progress) {
        return Prompts.<String>post((activity, answer) -> {
            EditText field = Ui.field(activity, "Password", "");
            field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
            return new AlertDialog.Builder(activity)
                    .setCustomTitle(Prompts.heading(activity,
                            (wrong ? "That password didn't work.\n" : "") + "Password for " + archive))
                    .setView(field)
                    .setPositiveButton("Extract", (d, w) -> answer.accept(field.getText().toString()))
                    .setNegativeButton("Cancel", (d, w) -> answer.accept(null));
        }, null).await(0, progress::isCancelled);
    }

    private static Conflicts conflicts(Jobs.Job job) {
        return (name, existing, incoming, canReplace) -> {
            String message = "\"" + name + "\" already exists\n"
                    + "There now: " + summary(existing) + "\nIncoming: " + summary(incoming);
            List<String> labels = new ArrayList<>();
            List<Conflicts.Decision> choices = new ArrayList<>();
            for (boolean all : new boolean[] {false, true}) {
                String suffix = all ? " (all that follow)" : "";
                if (canReplace) {
                    labels.add("Replace" + suffix);
                    choices.add(new Conflicts.Decision(Conflicts.Choice.REPLACE, all));
                }
                labels.add("Keep both" + suffix);
                choices.add(new Conflicts.Decision(Conflicts.Choice.KEEP_BOTH, all));
                labels.add("Skip" + suffix);
                choices.add(new Conflicts.Decision(Conflicts.Choice.SKIP, all));
            }
            Conflicts.Decision cancel = new Conflicts.Decision(Conflicts.Choice.CANCEL, false);
            labels.add("Cancel");
            choices.add(cancel);
            return Prompts.<Conflicts.Decision>post((activity, answer) -> new AlertDialog.Builder(activity)
                    .setCustomTitle(Prompts.heading(activity, message))
                    .setItems(labels.toArray(new String[0]), (d, i) -> answer.accept(choices.get(i))), cancel)
                    .await(0, job::isCancelled);
        };
    }

    private static String summary(Entry e) {
        return e.dir ? "folder" : Format.size(e.size) + "  " + Format.date(e.modified);
    }

    private static String problems(List<String> errors) {
        if (errors.isEmpty()) return "";
        StringBuilder b = new StringBuilder("\n" + errors.size() + " problem(s):");
        for (int i = 0; i < Math.min(6, errors.size()); i++) b.append('\n').append(errors.get(i));
        return b.toString();
    }

    void transfer(Loc from, List<String> names, Loc to, boolean move) {
        Fs source = fs(from);
        Fs target = fs(to);
        if (source == null || target == null) return;
        List<String> paths = new ArrayList<>();
        for (String n : names) paths.add(from.child(n).path);
        app().jobs().run((move ? "Move " : "Copy ") + describe(names), job -> {
            Transfer.Result r = new Transfer(source, target, move, conflicts(job), job).run(paths, to.path);
            return (r.cancelled ? "Cancelled after " : move ? "Moved " : "Copied ") + r.files
                    + " item(s)" + (r.skipped > 0 ? ", skipped " + r.skipped : "") + problems(r.errors);
        });
    }

    private void extract(Loc folder, List<String> archives, Loc dest, boolean newFolder) {
        Fs source = fs(folder);
        Fs target = fs(dest);
        if (source == null || target == null) return;
        app().jobs().run("Extract " + describe(archives), job -> {
            int files = 0;
            int skipped = 0;
            List<String> errors = new ArrayList<>();
            for (String archive : archives) {
                job.check();
                String into = dest.path;
                try {
                    if (newFolder) {
                        String base = PathUtil.baseName(archive);
                        if (base.endsWith(".7z")) base = PathUtil.baseName(base);
                        into = PathUtil.join(into, PathUtil.uniqueName(base, true, n -> {
                            try {
                                return target.stat(PathUtil.join(dest.path, n)) != null;
                            } catch (IOException e) {
                                throw new IllegalStateException(e.getMessage(), e);
                            }
                        }));
                        target.mkdir(into);
                    }
                    Extractor.Result r = new Extractor(source, folder.child(archive).path, target, into,
                            conflicts(job), job).run((name, wrong) -> askPassword(name, wrong, job));
                    files += r.files;
                    skipped += r.skipped;
                    errors.addAll(r.errors);
                } catch (Progress.Cancelled e) {
                    removeIfEmpty(target, into, newFolder);
                    throw e;
                } catch (IOException | RuntimeException e) {
                    removeIfEmpty(target, into, newFolder);
                    errors.add(archive + ": " + e.getMessage());
                }
            }
            return "Extracted " + files + " file(s)" + (skipped > 0 ? ", skipped " + skipped : "")
                    + problems(errors);
        });
    }

    private static void removeIfEmpty(Fs fs, String path, boolean created) {
        if (!created) return;
        try {
            if (fs.list(path).isEmpty()) fs.delete(path);
        } catch (IOException ignored) {
            // Leaving an empty folder behind is harmless.
        }
    }

    void delete(PaneView pane, List<Entry> targets, boolean permanentOnly) {
        if (targets.isEmpty()) return;
        Loc folder = pane.tab().loc;
        Fs fs = fs(folder);
        if (fs == null) return;
        List<String> names = names(targets);
        boolean local = LocalFs.ID.equals(folder.fs);
        Places.Volume volume = local ? places().volumeOf(folder.path) : null;
        Runnable forever = () -> app().jobs().run("Delete " + describe(names), job -> {
            List<String> errors = new ArrayList<>();
            int done = 0;
            for (String n : names) {
                try {
                    Tree.delete(fs, folder.child(n).path, job);
                    done++;
                } catch (Progress.Cancelled e) {
                    throw e;
                } catch (IOException | RuntimeException e) {
                    errors.add(n + ": " + e.getMessage());
                }
            }
            return "Deleted " + done + " item(s)" + problems(errors);
        });
        if (volume != null && !permanentOnly) {
            new AlertDialog.Builder(host)
                    .setCustomTitle(Prompts.heading(host, "Delete " + describe(names) + "?"))
                    .setPositiveButton("Move to Trash", (d, w) -> app().jobs().run("Trash " + describe(names), job -> {
                        List<String> errors = new ArrayList<>();
                        int done = 0;
                        for (String n : names) {
                            job.check();
                            try {
                                Trash.move(folder.child(n).path, volume.path);
                                done++;
                            } catch (IOException e) {
                                errors.add(e.getMessage());
                            }
                        }
                        return "Moved " + done + " item(s) to Trash" + problems(errors);
                    }))
                    .setNeutralButton("Delete forever", (d, w) -> forever.run())
                    .setNegativeButton("Cancel", null)
                    .show();
        } else {
            Ui.confirm(host, "Permanently delete " + describe(names)
                    + (local ? "" : " from the network share") + "? This can't be undone.",
                    "Delete forever", forever);
        }
    }

    void rename(PaneView pane, Entry entry) {
        if (entry == null) return;
        Loc folder = pane.tab().loc;
        Fs fs = fs(folder);
        if (fs == null) return;
        Ui.input(host, "Rename", entry.name, name -> {
            if (name.equals(entry.name)) return;
            if (!PathUtil.validName(name)) {
                Ui.toast(host, "That name isn't allowed");
                return;
            }
            quick(() -> fs.rename(folder.child(entry.name).path, folder.child(name).path),
                    () -> pane.tab().remembered.put(folder, name));
        });
    }

    private void newFolder(PaneView pane) {
        Loc folder = pane.tab().loc;
        Fs fs = fs(folder);
        if (fs == null) return;
        Ui.input(host, "New folder", "", name -> {
            if (!PathUtil.validName(name)) {
                Ui.toast(host, "That name isn't allowed");
                return;
            }
            quick(() -> {
                String path = folder.child(name).path;
                if (fs.stat(path) != null) throw new IOException(name + " already exists");
                fs.mkdir(path);
            }, () -> {
                if (pane.tab().loc.equals(folder)) pane.navigate(folder, name);
            });
        });
    }

    // ---- LocalSend

    private void send(Loc folder, List<String> names) {
        Fs fs = fs(folder);
        if (fs == null) return;
        List<String> paths = new ArrayList<>();
        for (String n : names) paths.add(folder.child(n).path);
        LocalShare share = app().share();
        share.search();

        ArrayAdapter<String> adapter = new ArrayAdapter<>(host, android.R.layout.simple_list_item_1);
        List<Device> shown = new ArrayList<>();
        ListView list = new ListView(host);
        list.setAdapter(adapter);
        AlertDialog dialog = new AlertDialog.Builder(host)
                .setCustomTitle(Prompts.heading(host,
                        "Send " + describe(names) + "\nOpen LocalSend on the other device"))
                .setView(list)
                .setPositiveButton("Enter IP address", (d, w) -> manual(fs, paths))
                .setNeutralButton("Search again", null)
                .setNegativeButton("Cancel", null)
                .create();
        list.setOnItemClickListener((parent, view, position, id) -> {
            dialog.dismiss();
            share.send(shown.get(position), fs, paths);
        });
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> share.search());
        main.post(new Runnable() {
            @Override public void run() {
                if (!dialog.isShowing()) return;
                List<Device> found = share.peers();
                List<String> labels = new ArrayList<>();
                for (Device d : found) labels.add(d.alias + "  (" + d.ip + ")");
                boolean same = labels.size() == adapter.getCount();
                for (int i = 0; same && i < labels.size(); i++) same = labels.get(i).equals(adapter.getItem(i));
                if (!same) {
                    shown.clear();
                    shown.addAll(found);
                    adapter.clear();
                    adapter.addAll(labels);
                    if (!found.isEmpty() && !list.hasFocus()) list.requestFocus();
                }
                main.postDelayed(this, 700);
            }
        });
    }

    private void manual(Fs fs, List<String> paths) {
        Ui.input(host, "IP address of the other device", "", address -> {
            if (address.isEmpty()) return;
            QUICK.execute(() -> {
                try {
                    Device peer = app().share().find(address);
                    main.post(() -> app().share().send(peer, fs, paths));
                } catch (IOException | RuntimeException e) {
                    main.post(() -> {
                        if (!host.isDestroyed()) {
                            Ui.message(host, "Couldn't reach " + address, String.valueOf(e.getMessage()));
                        }
                    });
                }
            });
        });
    }

    private void localSendSettings(PaneView pane) {
        Settings s = settings();
        Loc here = pane.tab().loc;
        new Ui.Menu()
                .add("Device name: " + s.alias(), () -> Ui.input(host, "Device name", s.alias(), v -> {
                    if (!v.isEmpty()) s.setAlias(v);
                    app().share().search();
                }))
                .add("PIN: " + (s.pin().isEmpty() ? "off" : "on"), () -> Ui.input(host,
                        "PIN senders must enter (empty turns it off)", s.pin(), s::setPin))
                .add("Receive folder: " + places().describe(s.receiveFolder()), () -> new Ui.Menu()
                        .add("Use " + places().describe(here), () -> s.setReceiveFolder(here))
                        .add("Use Download/LocalSend", () -> s.setReceiveFolder(
                                places().home().child("Download").child("LocalSend")))
                        .show(host, "Default receive folder"))
                .add("Receive while the app is closed: " + (s.background() ? "on" : "off"), () -> {
                    s.setBackground(!s.background());
                    app().share().update();
                    if (s.background()) {
                        app().jobs().keepAlive();
                        Ui.message(host, "Background receiving is on",
                                "While the app is not on screen, nobody can accept a transfer, so only "
                                + "senders who enter your PIN are accepted"
                                + (s.pin().isEmpty() ? ". Set a PIN now, or they will be declined." : ".")
                                + "\n\nAfter the TV restarts, open the app once to resume.");
                    }
                })
                .add("Connection status", () -> {
                    String problem = app().share().problem();
                    Ui.message(host, "LocalSend", "This TV: " + LocalShare.addresses() + "  port " + Device.PORT
                            + "\n" + (problem == null ? "Ready to receive" : problem));
                })
                .show(host, "LocalSend");
    }

    // ---- Places

    void places(PaneView pane) {
        Ui.Menu m = new Ui.Menu();
        for (Places.Volume v : places().volumes()) {
            m.add(v.name, () -> pane.navigate(new Loc(LocalFs.ID, v.path), null));
        }
        List<Settings.Share> shares = settings().shares();
        for (Settings.Share s : shares) {
            m.add("Network: " + s.label(), () -> pane.navigate(new Loc(s.id, "/"), null));
        }
        m.add("Add network share…", () -> editShare(pane, null));
        if (!shares.isEmpty()) {
            m.add("Edit or remove a share…", () -> {
                Ui.Menu list = new Ui.Menu();
                for (Settings.Share s : shares) {
                    list.add(s.label(), () -> new Ui.Menu()
                            .add("Edit", () -> editShare(pane, s))
                            .add("Remove", () -> Ui.confirm(host, "Remove " + s.label()
                                    + "? Files on the share are not touched.", "Remove", () -> removeShare(s.id)))
                            .show(host, s.label()));
                }
                list.show(host, "Network shares");
            });
        }
        m.add("Trash…", this::trash);
        m.add("LocalSend settings…", () -> localSendSettings(pane));
        m.add("How to use", this::help);
        m.show(host, "Places");
    }

    private void editShare(PaneView pane, Settings.Share existing) {
        Settings.Share old = existing == null ? new Settings.Share() : existing;
        LinearLayout form = new LinearLayout(host);
        form.setOrientation(LinearLayout.VERTICAL);
        int pad = Ui.dp(host, 20);
        form.setPadding(pad, 0, pad, 0);
        EditText server = Ui.field(host, "Server (IP address or name)", old.host);
        EditText share = Ui.field(host, "Share name", old.share);
        EditText user = Ui.field(host, "User name (empty for guest)", old.user);
        EditText password = Ui.field(host, "Password", old.password);
        password.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        EditText domain = Ui.field(host, "Domain (usually empty)", old.domain);
        EditText name = Ui.field(host, "Display name (optional)", old.name);
        for (EditText field : new EditText[] {server, share, user, password, domain, name}) form.addView(field);
        ScrollView scroll = new ScrollView(host);
        scroll.addView(form);
        new AlertDialog.Builder(host)
                .setTitle(existing == null ? "Add network share" : "Edit network share")
                .setView(scroll)
                .setPositiveButton("Save", (d, w) -> {
                    Settings.Share s = new Settings.Share();
                    s.id = existing == null ? "smb-" + UUID.randomUUID() : existing.id;
                    s.host = server.getText().toString().trim().replace("smb://", "").replace("\\", "/")
                            .replaceAll("^/+|/+$", "");
                    s.share = share.getText().toString().trim().replace("\\", "/").replaceAll("^/+|/+$", "");
                    s.user = user.getText().toString().trim();
                    s.password = password.getText().toString();
                    s.domain = domain.getText().toString().trim();
                    s.name = name.getText().toString().trim();
                    if (s.host.isEmpty() || s.share.isEmpty() || s.host.contains("/") || s.share.contains("/")) {
                        Ui.message(host, "Not saved", "Enter a server and a single share name, "
                                + "for example 192.168.1.10 and Media.");
                        return;
                    }
                    List<Settings.Share> all = settings().shares();
                    all.removeIf(x -> x.id.equals(s.id));
                    all.add(s);
                    try {
                        settings().setShares(all);
                    } catch (Exception e) {
                        Ui.message(host, "Not saved", String.valueOf(e.getMessage()));
                        return;
                    }
                    places().forget(s.id);
                    pane.navigate(new Loc(s.id, "/"), null);
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void removeShare(String id) {
        List<Settings.Share> all = settings().shares();
        all.removeIf(x -> x.id.equals(id));
        try {
            settings().setShares(all);
        } catch (Exception e) {
            Ui.message(host, "Not removed", String.valueOf(e.getMessage()));
        }
        places().forget(id);
        host.reloadBoth();
    }

    private void trash() {
        List<Places.Volume> volumes = places().volumes();
        QUICK.execute(() -> {
            List<Trash.Item> items = new ArrayList<>();
            for (Places.Volume v : volumes) items.addAll(Trash.list(v.path));
            main.post(() -> {
                if (!host.isDestroyed()) showTrash(items);
            });
        });
    }

    private void showTrash(List<Trash.Item> items) {
        if (items.isEmpty()) {
            Ui.message(host, "Trash", "The trash is empty.");
            return;
        }
        String[] labels = new String[items.size()];
        for (int i = 0; i < labels.length; i++) {
            Trash.Item item = items.get(i);
            labels[i] = item.file.getName() + "\n" + Format.date(item.deletedAt) + "  from "
                    + PathUtil.parent(item.originalPath);
        }
        new AlertDialog.Builder(host)
                .setTitle("Trash")
                .setItems(labels, (d, i) -> new Ui.Menu()
                        .add("Restore", () -> quick(() -> Trash.restore(items.get(i)), this::trash))
                        .add("Delete forever", () -> Ui.confirm(host, "Permanently delete "
                                + items.get(i).file.getName() + "?", "Delete forever",
                                () -> purge(items.subList(i, i + 1))))
                        .show(host, items.get(i).file.getName()))
                .setNeutralButton("Empty trash", (d, w) -> Ui.confirm(host,
                        "Permanently delete all " + items.size() + " item(s) in the trash?",
                        "Empty trash", () -> purge(items)))
                .setNegativeButton("Close", null)
                .show();
    }

    private void purge(List<Trash.Item> items) {
        app().jobs().run("Empty trash", job -> {
            for (Trash.Item item : items) Trash.purge(item, job);
            return "Deleted " + items.size() + " item(s)";
        });
    }

    private void help() {
        Ui.message(host, "How to use",
                "REMOTE\n"
                + "OK: open.  Hold OK: actions.\n"
                + "Play/Pause: select several (or use the actions menu), then OK adds more. Back clears.\n"
                + "Left/Right: move between panes.  Up from the first row: tabs and toolbar.\n"
                + "Down from the last row: the transfer bar.\n\n"
                + "MOUSE\n"
                + "Double-click: open.  Right-click: actions.\n"
                + "Drag from empty space: draw a selection box.  Ctrl adds.\n"
                + "Drag files to the other pane, a folder or a tab.  Ctrl copies, Shift moves.\n"
                + "Ctrl-click and Shift-click select.  Ctrl + wheel changes icon size.\n"
                + "In details view, drag a name to move it; drag other columns to draw a box.\n\n"
                + "KEYBOARD\n"
                + "Tab switches panes. Ctrl+A, Ctrl+T, Ctrl+W, F2, F5, Delete, Backspace.");
    }
}
