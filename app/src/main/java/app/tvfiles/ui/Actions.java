package app.tvfiles.ui;

import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.widget.EditText;
import app.tvfiles.App;
import app.tvfiles.FilesProvider;
import app.tvfiles.Jobs;
import app.tvfiles.LocalShare;
import app.tvfiles.Places;
import app.tvfiles.Prompts;
import app.tvfiles.R;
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
import app.tvfiles.core.Undo;
import app.tvfiles.core.Virtual;
import app.tvfiles.localsend.Device;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.function.Consumer;
import java.util.Collections;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Everything the menus, buttons and shortcuts can do. */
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

    private static List<Loc> locations(Loc folder, List<Entry> entries) {
        List<Loc> out = new ArrayList<>();
        for (Entry e : entries) out.add(e.at(folder));
        return out;
    }

    private static List<Loc> selected(PaneView pane) {
        return locations(pane.tab().loc, pane.tab().selection.targets());
    }

    private static String describe(List<Loc> items) {
        return items.size() == 1 ? PathUtil.name(items.get(0).path) : items.size() + " items";
    }

    /** Groups paths by the storage they are on, keeping their order. */
    private static Map<String, List<String>> byStorage(List<Loc> items) {
        Map<String, List<String>> out = new LinkedHashMap<>();
        for (Loc item : items) out.computeIfAbsent(item.fs, k -> new ArrayList<>()).add(item.path);
        return out;
    }

    private static boolean anyInTrash(List<Loc> items) {
        for (Loc item : items) if (Virtual.insideTrash(item)) return true;
        return false;
    }

    // ---- Opening

    void open(PaneView pane, Entry entry) {
        Loc folder = pane.tab().loc;
        Loc loc = entry.at(folder);
        if (entry.dir) {
            host.compare().opening(pane, entry);
            pane.navigate(loc, null);
        } else if (Format.isImage(entry.title())) {
            view(pane, entry);
        } else if (Format.isArchive(entry.title())) {
            MenuList m = new MenuList();
            addExtract(m, pane, java.util.Collections.singletonList(loc));
            m.add(R.drawable.ic_open, "Open with another app", () -> external(loc, true));
            host.showMenu(m, entry.title());
        } else {
            external(loc, false);
        }
    }

    /** Shows a picture, with the other pictures in the list reachable by Left and Right. */
    private void view(PaneView pane, Entry entry) {
        Loc folder = pane.tab().loc;
        Loc loc = entry.at(folder);
        Fs fs = fs(loc);
        if (fs == null) return;
        List<String> paths = new ArrayList<>();
        for (Entry e : pane.tab().selection.items()) {
            if (!e.dir && Format.isImage(e.title()) && e.at(folder).fs.equals(loc.fs)) {
                paths.add(e.at(folder).path);
            }
        }
        ImageViewerActivity.show(host, fs, paths, paths.indexOf(loc.path));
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

    private String title(PaneView pane, boolean background) {
        List<Entry> targets = pane.tab().selection.targets();
        if (background || targets.isEmpty()) return places().title(pane.tab().loc);
        return targets.size() == 1 ? targets.get(0).title() : targets.size() + " items";
    }

    private MenuList build(PaneView pane, boolean background, boolean popup) {
        return background || pane.tab().selection.targets().isEmpty()
                ? folderMenu(pane, popup) : fileMenu(pane, popup);
    }

    /** The actions for the selection or, in the background, for the folder. */
    void menu(PaneView pane, boolean background, boolean popup) {
        MenuList m = build(pane, background, popup);
        if (popup) {
            int[] at = pane.files.screenPoint(pane.tab().selection.cursor());
            host.showPopup(m, at[0], at[1], true);
        } else {
            m.showLarge(host, title(pane, background));
        }
    }

    void popupMenu(PaneView pane, boolean background, float x, float y) {
        host.showPopup(build(pane, background, true), x, y, false);
    }

    void keyboardMenu(PaneView pane) {
        Tab t = pane.tab();
        pane.files.requestFocus();
        boolean background = t.selection.cursorEntry() == null;
        if (!background && t.selection.count() == 0) t.selection.context(t.selection.cursor());
        pane.updateStatus();
        pane.files.invalidate();
        menu(pane, background, true);
    }

    void toolbarMenu(PaneView pane) {
        boolean background = pane.tab().selection.count() == 0;
        MenuList m = build(pane, background, host.mouseInUse());
        m.divider();
        boolean single = host.single();
        m.add(single ? R.drawable.ic_panes : R.drawable.ic_tabs, single ? "Two panes" : "Tabs only view",
                () -> host.setSingle(!single)).shortcut("Ctrl+D");
        m.add(R.drawable.ic_compare, host.compare().on() ? "Stop comparing" : "Compare panes",
                host.compare()::toggle).shortcut("Ctrl+E");
        m.add(R.drawable.ic_quit, "Quit TV Files", host::quit).shortcut("Ctrl+Q");
        host.showMenu(m, title(pane, background));
    }

    private MenuList fileMenu(PaneView pane, boolean popup) {
        Tab tab = pane.tab();
        Loc folder = tab.loc;
        List<Entry> targets = tab.selection.targets();
        List<Loc> items = locations(folder, targets);
        Entry cursor = tab.selection.cursorEntry();
        Entry first = targets.get(0);
        boolean one = targets.size() == 1;
        boolean trashList = Virtual.isTrash(folder);
        boolean inTrash = anyInTrash(items);
        Loc other = host.other(pane).tab().loc;
        boolean otherUsable = !Virtual.isVirtual(other) && !Virtual.insideTrash(other);

        MenuList m = new MenuList();
        if (trashList) m.add(R.drawable.ic_undo, "Restore", () -> restore(items)).bold();
        MenuList.Item open = m.add(R.drawable.ic_open, "Open", () -> open(pane, first)).shortcut("Enter")
                .enabled(one);
        if (!trashList) open.bold();
        if (one && first.dir) m.add(R.drawable.ic_tab_new, "Open in new tab", () -> pane.newTab(items.get(0)));
        if (one && first.dir && !inTrash) {
            m.add(R.drawable.ic_chart, "Storage breakdown", () -> StorageScreen.open(host, items.get(0)));
        }
        if (Virtual.isSearch(folder)) {
            m.add(R.drawable.ic_folder, "Open file location", () -> {
                Loc at = items.get(0);
                pane.navigate(at.parent(), PathUtil.name(at.path));
                pane.files.requestFocus();
            }).enabled(one);
        }
        MenuList with = new MenuList();
        with.add("Default app", () -> external(items.get(0), false));
        with.add("Choose an app…", () -> external(items.get(0), true));
        if (one && !first.dir && Format.isImage(first.title())) {
            with.add("Picture viewer", () -> view(pane, first));
        }
        m.sub(R.drawable.ic_open, "Open with", with).enabled(one && !first.dir);
        List<Loc> archives = new ArrayList<>();
        for (Entry e : targets) if (!e.dir && Format.isArchive(e.title())) archives.add(e.at(folder));
        if (!archives.isEmpty()) {
            MenuList extract = new MenuList();
            addExtract(extract, pane, archives);
            m.sub(R.drawable.ic_extract, "Extract", extract);
        }
        m.divider();
        m.add(R.drawable.ic_cut, "Cut", () -> clip(items, true)).shortcut("Ctrl+X");
        m.add(R.drawable.ic_copy, "Copy", () -> clip(items, false)).shortcut("Ctrl+C");
        // Pasting onto a folder puts the files inside it.
        Loc into = one && first.dir ? items.get(0) : folder;
        m.add(R.drawable.ic_paste, "Paste", () -> pasteInto(into)).shortcut("Ctrl+V")
                .enabled(canPaste(into));
        m.divider();
        if (host.single()) {
            MenuList move = tabChoices(pane, folder, to -> transfer(items, to, true));
            m.sub(R.drawable.ic_move_other, "Move to tab", move).enabled(!move.items.isEmpty());
            MenuList copy = tabChoices(pane, folder, to -> transfer(items, to, false));
            m.sub(R.drawable.ic_copy_other, "Copy to tab", copy).enabled(!copy.items.isEmpty());
        } else {
            m.add(R.drawable.ic_move_other, "Move to other pane", () -> transfer(items, other, true))
                    .enabled(otherUsable);
            m.add(R.drawable.ic_copy_other, "Copy to other pane", () -> transfer(items, other, false))
                    .enabled(otherUsable);
        }
        m.sub(R.drawable.ic_send, "Send with LocalSend", sendMenu(items));
        m.divider();
        Entry renamed = one || cursor == null ? first : cursor;
        m.add(R.drawable.ic_rename, "Rename", () -> {
            if (popup) pane.startRename(renamed);
            else renameDialog(pane, renamed);
        }).shortcut("F2").enabled(one && !trashList);
        m.add(R.drawable.ic_trash, "Move to trash", () -> trash(items)).shortcut("Del").enabled(!inTrash);
        m.add(R.drawable.ic_delete_forever, "Delete permanently", () -> deleteForever(items))
                .shortcut("Shift+Del");
        m.divider();
        if (!popup) {
            // The remote's way to build up a selection and to reach the folder's actions.
            String name = cursor == null ? null : cursor.name;
            m.add(R.drawable.ic_select_all, "Select / unselect (multi-select)", () -> {
                tab.selection.toggle(tab.selection.indexOf(name));
                pane.updateStatus();
                pane.files.invalidate();
            }).enabled(name != null);
            m.sub(R.drawable.ic_folder, "Folder actions", folderMenu(pane, false));
        }
        m.add(R.drawable.ic_info, "Properties", () -> properties(folder, targets)).shortcut("Alt+Enter");
        return m;
    }

    private void addExtract(MenuList m, PaneView pane, List<Loc> archives) {
        Loc folder = pane.tab().loc;
        Loc other = host.other(pane).tab().loc;
        boolean here = !Virtual.isVirtual(folder) && !Virtual.insideTrash(folder);
        // In a search, "here" means beside the archive.
        m.add(R.drawable.ic_extract, "Extract here", () -> extract(archives, here ? folder : null, false))
                .enabled(!Virtual.isTrash(folder));
        m.add(R.drawable.ic_new_folder, "Extract to a new folder",
                () -> extract(archives, here ? folder : null, true)).enabled(!Virtual.isTrash(folder));
        if (host.single()) {
            MenuList into = tabChoices(pane, folder, to -> extract(archives, to, false));
            m.sub(R.drawable.ic_copy_other, "Extract to tab", into).enabled(!into.items.isEmpty());
        } else {
            m.add(R.drawable.ic_copy_other, "Extract to other pane (" + places().title(other) + ")",
                    () -> extract(archives, other, false))
                    .enabled(!Virtual.isVirtual(other) && !Virtual.insideTrash(other));
        }
    }

    /** The other open tabs, as places to send something. */
    private MenuList tabChoices(PaneView pane, Loc except, Consumer<Loc> chosen) {
        List<Loc> folders = pane.tabFolders(except);
        List<String> titles = new ArrayList<>();
        for (Loc loc : folders) titles.add(places().title(loc));
        MenuList m = new MenuList();
        for (int i = 0; i < folders.size(); i++) {
            Loc loc = folders.get(i);
            String title = titles.get(i);
            // Folders of the same name are told apart by what they are in.
            if (Collections.frequency(titles, title) > 1 && !places().isRoot(loc)) {
                title += "  (in " + places().title(places().parent(loc)) + ")";
            }
            m.add(R.drawable.ic_folder, title, () -> chosen.accept(loc));
        }
        return m;
    }

    private MenuList folderMenu(PaneView pane, boolean popup) {
        Tab tab = pane.tab();
        Loc folder = tab.loc;
        boolean real = !Virtual.isVirtual(folder);
        MenuList m = new MenuList();
        if (Virtual.isTrash(folder)) {
            m.add(R.drawable.ic_delete_forever, "Empty trash", this::emptyTrash)
                    .enabled(!tab.selection.items().isEmpty());
        }
        m.sub(R.drawable.ic_grid, "View", viewChoices(pane));
        m.sub(R.drawable.ic_sort, "Sort by", sortChoices(pane));
        m.add(R.drawable.ic_refresh, "Refresh", () -> {
            app().sizes().invalidate();
            pane.reload();
        }).shortcut("F5");
        m.add(R.drawable.ic_chart, "Storage breakdown", () -> StorageScreen.open(host, folder)).enabled(real);
        m.divider();
        m.add(R.drawable.ic_paste, "Paste", () -> pasteInto(folder)).shortcut("Ctrl+V").enabled(canPaste(folder));
        m.add(R.drawable.ic_new_folder, "New folder", () -> newFolder(pane, popup))
                .shortcut("Ctrl+Shift+N").enabled(real);
        m.add(R.drawable.ic_tab_new, "New tab", () -> pane.newTab()).shortcut("Ctrl+T");
        m.add(R.drawable.ic_select_all, "Select all", () -> selectAll(pane)).shortcut("Ctrl+A")
                .enabled(!tab.selection.items().isEmpty());
        Undo.Step last = app().undo().peek();
        m.add(R.drawable.ic_undo, last == null ? "Undo" : "Undo: " + shorten(last.title()), this::undo)
                .shortcut("Ctrl+Z").enabled(last != null);
        if (!host.single()) {
            m.add(R.drawable.ic_copy_other, "Show this folder in other pane",
                    () -> host.other(pane).navigate(folder, null));
        }
        m.divider();
        m.add(R.drawable.ic_info, "Properties", () -> properties(folder, new ArrayList<>()))
                .enabled(real);
        return m;
    }

    private static String shorten(String s) {
        return s.length() <= 34 ? s : s.substring(0, 33) + "…";
    }

    private MenuList viewChoices(PaneView pane) {
        Tab t = pane.tab();
        MenuList m = new MenuList();
        m.add(R.drawable.ic_grid, "Icons" + (t.grid ? "  ✓" : ""), () -> pane.setGrid(true));
        m.add(R.drawable.ic_list, "Details" + (t.grid ? "" : "  ✓"), () -> pane.setGrid(false));
        m.divider();
        m.add(R.drawable.ic_zoom_in, "Larger icons", () -> pane.resize(1)).shortcut("Ctrl+wheel");
        m.add(R.drawable.ic_zoom_out, "Smaller icons", () -> pane.resize(-1));
        m.divider();
        m.add(settings().showHidden() ? "Hide hidden files" : "Show hidden files", this::toggleHidden);
        m.add(R.drawable.ic_chart, "Folder sizes and item counts" + (settings().folderSizes() ? "  ✓" : ""),
                host::toggleFolderSizes);
        return m;
    }

    private MenuList sortChoices(PaneView pane) {
        Tab t = pane.tab();
        MenuList m = new MenuList();
        for (Sorter.Key key : Sorter.Key.values()) {
            m.add(PaneView.label(key) + (key == t.sort ? "  ✓" : ""), () -> pane.sort(key, t.ascending));
        }
        m.divider();
        m.add("Ascending" + (t.ascending ? "  ✓" : ""), () -> pane.sort(t.sort, true));
        m.add("Descending" + (t.ascending ? "" : "  ✓"), () -> pane.sort(t.sort, false));
        return m;
    }

    void sortMenu(PaneView pane) { host.showMenu(sortChoices(pane), "Sort by"); }

    private void toggleHidden() {
        settings().setShowHidden(!settings().showHidden());
        host.reloadBoth();
    }

    void tabMenu(PaneView pane, int index) {
        Loc loc = pane.tabLoc(index);
        MenuList m = new MenuList();
        m.add(R.drawable.ic_tab_new, "New tab", () -> {
            if (index != pane.currentTab()) pane.select(index);
            pane.newTab();
        }).shortcut("Ctrl+T");
        m.add(R.drawable.ic_close, "Close tab", () -> pane.close(index)).shortcut("Ctrl+W")
                .enabled(pane.tabCount() > 1);
        m.add("Close other tabs", () -> pane.closeOthers(index)).enabled(pane.tabCount() > 1);
        if (!host.single()) {
            m.add(R.drawable.ic_copy_other, "Open in other pane", () -> host.other(pane).newTab(loc));
        }
        host.showMenu(m, places().title(loc));
    }

    // ---- Clipboard

    void copy(PaneView pane) { clip(selected(pane), false); }
    void cut(PaneView pane) { clip(selected(pane), true); }
    void paste(PaneView pane) { pasteInto(pane.tab().loc); }

    private void clip(List<Loc> items, boolean move) {
        if (items.isEmpty()) return;
        app().setClipboard(items, move);
        host.redraw();
        Ui.toast(host, (move ? "Cut " : "Copied ") + describe(items) + ". Open a folder and paste.");
    }

    private boolean canPaste(Loc folder) {
        return !app().clipboard().isEmpty() && !Virtual.isVirtual(folder) && !Virtual.insideTrash(folder);
    }

    private void pasteInto(Loc folder) {
        if (app().clipboard().isEmpty()) {
            Ui.toast(host, "Nothing has been cut or copied");
            return;
        }
        if (!canPaste(folder)) {
            Ui.toast(host, "Files can't be pasted here");
            return;
        }
        List<Loc> items = app().clipboard();
        boolean move = app().clipboardIsCut();
        if (move) app().setClipboard(new ArrayList<>(), false);
        transfer(items, folder, move);
        host.redraw();
    }

    void selectAll(PaneView pane) {
        pane.tab().selection.selectAll();
        pane.updateStatus();
        pane.files.invalidate();
    }

    void undo() {
        Undo.Step step = app().undo().pop();
        if (step == null) {
            Ui.toast(host, "Nothing to undo");
            return;
        }
        app().jobs().run("Undo", job -> {
            List<String> errors = step.undo(job);
            return step.title() + (errors.isEmpty() ? " — undone" : problems(errors));
        });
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

    /** Several undo steps made by one action. */
    private static Undo.Step together(String title, List<Undo.Step> steps) {
        return new Undo.Step() {
            @Override public String title() { return title; }
            @Override public List<String> undo(Progress progress) throws IOException {
                List<String> errors = new ArrayList<>();
                for (int i = steps.size() - 1; i >= 0; i--) errors.addAll(steps.get(i).undo(progress));
                return errors;
            }
        };
    }

    void transfer(List<Loc> items, Loc to, boolean move) {
        Fs target = fs(to);
        if (target == null || items.isEmpty()) return;
        Map<Fs, List<String>> groups = new LinkedHashMap<>();
        for (Map.Entry<String, List<String>> g : byStorage(items).entrySet()) {
            Fs source = fs(new Loc(g.getKey(), "/"));
            if (source == null) return;
            groups.put(source, g.getValue());
        }
        String title = (move ? "Move " : "Copy ") + describe(items);
        app().jobs().run(title, job -> {
            int files = 0;
            int skipped = 0;
            boolean cancelled = false;
            List<String> errors = new ArrayList<>();
            List<Undo.Step> steps = new ArrayList<>();
            for (Map.Entry<Fs, List<String>> group : groups.entrySet()) {
                Transfer.Result r = new Transfer(group.getKey(), target, move, conflicts(job), job)
                        .run(group.getValue(), to.path);
                files += r.files;
                skipped += r.skipped;
                errors.addAll(r.errors);
                if (move) {
                    boolean fromTrash = false;
                    for (String path : group.getValue()) {
                        if (!Virtual.insideTrash(new Loc(group.getKey().id(), path))) continue;
                        fromTrash = true;
                        if (LocalFs.ID.equals(group.getKey().id())) Trash.forgetMoved(path);
                    }
                    // Taking things out of the trash is not offered for undo.
                    if (!fromTrash && !r.journal.isEmpty()) {
                        steps.add(Undo.move(title, group.getKey(), target, r.journal));
                    }
                }
                if (r.cancelled) {
                    cancelled = true;
                    break;
                }
            }
            if (!steps.isEmpty()) app().offerUndo(together(title, steps));
            return (cancelled ? "Cancelled after " : move ? "Moved " : "Copied ") + files
                    + " item(s)" + (skipped > 0 ? ", skipped " + skipped : "") + problems(errors);
        });
    }

    /** Extracts into dest, or beside each archive when dest is null. */
    private void extract(List<Loc> archives, Loc dest, boolean newFolder) {
        app().jobs().run("Extract " + describe(archives), job -> {
            int files = 0;
            int skipped = 0;
            List<String> errors = new ArrayList<>();
            for (Loc item : archives) {
                job.check();
                String archive = PathUtil.name(item.path);
                Loc beside = dest != null ? dest : item.parent();
                Fs source = places().fs(item.fs);
                Fs target = places().fs(beside.fs);
                if (source == null || target == null) {
                    errors.add(archive + ": that network share is no longer saved");
                    continue;
                }
                String into = beside.path;
                try {
                    if (newFolder) {
                        String base = PathUtil.baseName(archive);
                        if (base.endsWith(".7z")) base = PathUtil.baseName(base);
                        into = PathUtil.join(into, PathUtil.uniqueName(base, true, n -> {
                            try {
                                return target.stat(PathUtil.join(beside.path, n)) != null;
                            } catch (IOException e) {
                                throw new IllegalStateException(e.getMessage(), e);
                            }
                        }));
                        target.mkdir(into);
                    }
                    Extractor.Result r = new Extractor(source, item.path, target, into,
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

    // ---- Deleting and the trash

    void deleteSelected(PaneView pane, boolean permanently) {
        List<Loc> items = selected(pane);
        if (items.isEmpty()) return;
        if (permanently || anyInTrash(items)) deleteForever(items);
        else trash(items);
    }

    /**
     * The toolbar's Delete button: to the trash, or for good when asked for or already there.
     * Anything that wasn't explicitly selected is confirmed first.
     */
    void deleteButton(PaneView pane, boolean permanently) {
        List<Loc> items = selected(pane);
        if (items.isEmpty()) {
            Ui.toast(host, "Select something to delete");
            return;
        }
        if (permanently || anyInTrash(items)) {
            deleteForever(items);
            return;
        }
        boolean network = false;
        for (Loc item : items) network |= !LocalFs.ID.equals(item.fs);
        // Network files are always confirmed by trash itself.
        if (pane.tab().selection.count() > 0 || network) {
            trash(items);
        } else {
            Ui.confirm(host, "Move " + describe(items) + " to the trash?", "Move to trash", () -> trash(items));
        }
    }

    void deleteMenu(PaneView pane) {
        List<Loc> items = selected(pane);
        boolean any = !items.isEmpty();
        MenuList m = new MenuList();
        m.add(R.drawable.ic_trash, "Move to trash", () -> trash(items)).enabled(any && !anyInTrash(items));
        m.add(R.drawable.ic_delete_forever, "Delete permanently…", () -> deleteForever(items))
                .shortcut("Shift+Del").enabled(any);
        if (!any) {
            Ui.toast(host, "Select something to delete");
            return;
        }
        host.showMenu(m, "Delete " + describe(items));
    }

    /** Moves local files to the trash. Network files have none, so it asks before deleting them. */
    void trash(List<Loc> items) {
        List<Loc> keepable = new ArrayList<>();
        List<Loc> permanent = new ArrayList<>();
        for (Loc item : items) {
            if (Virtual.insideTrash(item)) continue;
            boolean local = LocalFs.ID.equals(item.fs) && places().volumeOf(item.path) != null;
            (local ? keepable : permanent).add(item);
        }
        if (keepable.isEmpty() && permanent.isEmpty()) return;
        List<Loc> all = new ArrayList<>(keepable);
        all.addAll(permanent);
        String title = "Move to trash: " + describe(all);
        Runnable go = () -> app().jobs().run("Trash " + describe(all), job -> {
            List<String> errors = new ArrayList<>();
            List<Trash.Item> moved = new ArrayList<>();
            int deleted = 0;
            for (Loc item : keepable) {
                job.check();
                try {
                    Places.Volume volume = places().volumeOf(item.path);
                    if (volume == null) throw new IOException("The drive was removed");
                    moved.add(Trash.move(item.path, volume.path));
                } catch (IOException e) {
                    errors.add(e.getMessage());
                }
            }
            // Offered before the slower part, so cancelling that still leaves undo.
            if (!moved.isEmpty()) app().offerUndo(Undo.trash(title, moved));
            for (Loc item : permanent) {
                if (delete(item, job, errors)) deleted++;
            }
            return (moved.isEmpty() ? "" : "Moved " + moved.size() + " item(s) to Trash")
                    + (deleted > 0 ? (moved.isEmpty() ? "" : ", ") + "deleted " + deleted : "")
                    + problems(errors);
        });
        if (permanent.isEmpty()) {
            go.run();
        } else {
            Ui.confirm(host, "Network shares have no trash. Permanently delete " + describe(permanent)
                    + "? This can't be undone.", "Delete forever", go);
        }
    }

    private boolean delete(Loc item, Progress progress, List<String> errors) throws Progress.Cancelled {
        String name = PathUtil.name(item.path);
        try {
            Fs fs = places().fs(item.fs);
            if (fs == null) throw new IOException("That network share is no longer saved");
            Tree.delete(fs, item.path, progress);
            if (LocalFs.ID.equals(item.fs)) Trash.forgetMoved(item.path);
            return true;
        } catch (Progress.Cancelled e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            errors.add(name + ": " + e.getMessage());
            return false;
        }
    }

    private void deleteForever(List<Loc> items) {
        if (items.isEmpty()) return;
        Ui.confirm(host, "Permanently delete " + describe(items) + "? This can't be undone.",
                "Delete forever", () -> app().jobs().run("Delete " + describe(items), job -> {
                    List<String> errors = new ArrayList<>();
                    int done = 0;
                    for (Loc item : items) if (delete(item, job, errors)) done++;
                    return "Deleted " + done + " item(s)" + problems(errors);
                }));
    }

    private void restore(List<Loc> items) {
        app().jobs().run("Restore " + describe(items), job -> {
            List<String> errors = new ArrayList<>();
            int done = 0;
            for (Loc item : items) {
                job.check();
                try {
                    Places.Volume volume = places().volumeOf(item.path);
                    Trash.Item found = null;
                    if (volume != null) {
                        for (Trash.Item t : Trash.list(volume.path)) {
                            if (t.file.getPath().equals(item.path)) found = t;
                        }
                    }
                    if (found == null) throw new IOException("No longer in the trash");
                    Trash.restore(found);
                    done++;
                } catch (IOException e) {
                    errors.add(PathUtil.name(item.path) + ": " + e.getMessage());
                }
            }
            return "Restored " + done + " item(s)" + problems(errors);
        });
    }

    void emptyTrash() {
        List<Places.Volume> volumes = places().volumes();
        QUICK.execute(() -> {
            List<Trash.Item> items = new ArrayList<>();
            for (Places.Volume v : volumes) items.addAll(Trash.list(v.path));
            main.post(() -> {
                if (host.isDestroyed()) return;
                if (items.isEmpty()) {
                    Ui.toast(host, "The trash is empty");
                    return;
                }
                Ui.confirm(host, "Permanently delete all " + items.size() + " item(s) in the trash?",
                        "Empty trash", () -> app().jobs().run("Empty trash", job -> {
                            for (Trash.Item item : items) Trash.purge(item, job);
                            return "Deleted " + items.size() + " item(s)";
                        }));
            });
        });
    }

    // ---- Names

    /** F2: renames the item under the cursor, in place. */
    void rename(PaneView pane) {
        Entry e = pane.tab().selection.cursorEntry();
        if (e == null) return;
        if (Virtual.isTrash(pane.tab().loc)) {
            Ui.toast(host, "Restore it before renaming");
            return;
        }
        pane.startRename(e);
    }

    private void renameDialog(PaneView pane, Entry entry) {
        Loc folder = pane.tab().loc;
        Ui.input(host, "Rename", entry.title(), name -> renameTo(pane, folder, entry, name));
    }

    void renameTo(PaneView pane, Loc folder, Entry entry, String name) {
        if (name.isEmpty() || name.equals(entry.title())) return;
        if (!PathUtil.validName(name)) {
            Ui.toast(host, "That name isn't allowed");
            return;
        }
        Loc from = entry.at(folder);
        Fs fs = fs(from);
        if (fs == null) return;
        String to = PathUtil.join(PathUtil.parent(from.path), name);
        quick(() -> {
            if (!to.equalsIgnoreCase(from.path) && fs.stat(to) != null) {
                throw new IOException(name + " already exists");
            }
            fs.rename(from.path, to);
            app().offerUndo(Undo.rename(fs, from.path, to));
        }, () -> {
            if (pane.tab().loc.equals(folder) && !Virtual.isVirtual(folder)) pane.reload(name);
        });
    }

    void newFolder(PaneView pane) { newFolder(pane, host.mouseInUse()); }

    /** With a mouse the folder appears at once, ready to be named; a remote is asked first. */
    private void newFolder(PaneView pane, boolean inPlace) {
        Loc folder = pane.tab().loc;
        if (Virtual.isVirtual(folder) || Virtual.insideTrash(folder)) {
            Ui.toast(host, "A folder can't be made here");
            return;
        }
        Fs fs = fs(folder);
        if (fs == null) return;
        if (inPlace) {
            String[] made = new String[1];
            quick(() -> {
                made[0] = PathUtil.uniqueName("New folder", true, n -> {
                    try {
                        return fs.stat(folder.child(n).path) != null;
                    } catch (IOException e) {
                        throw new IllegalStateException(e.getMessage(), e);
                    }
                });
                fs.mkdir(folder.child(made[0]).path);
            }, () -> {
                if (pane.tab().loc.equals(folder)) pane.reloadAndRename(made[0]);
            });
            return;
        }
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
                if (pane.tab().loc.equals(folder)) pane.reload(name);
            });
        });
    }

    void search(PaneView pane) {
        Loc here = pane.tab().loc;
        if (Virtual.isTrash(here)) {
            Ui.toast(host, "Search starts from a folder");
            return;
        }
        Loc base = Virtual.isSearch(here) ? Virtual.base(here) : here;
        String last = Virtual.isSearch(here) ? Virtual.query(here) : "";
        Ui.input(host, "Search in " + places().title(base) + " and its folders", last, query -> {
            if (query.isEmpty()) return;
            pane.navigate(Virtual.search(base, query), null);
            pane.files.requestFocus();
        });
    }

    // ---- Properties

    void propertiesOfSelection(PaneView pane) {
        properties(pane.tab().loc, pane.tab().selection.targets());
    }

    /** Details of the given items, or of the folder itself when there are none. */
    private void properties(Loc folder, List<Entry> entries) {
        PropertiesDialog.show(host, folder, entries);
    }

    // ---- LocalSend

    private MenuList sendMenu(List<Loc> items) {
        LocalShare share = app().share();
        MenuList m = new MenuList();
        List<String> listed = new ArrayList<>();
        for (Device d : share.peers()) {
            listed.add(d.fingerprint);
            m.add(R.drawable.ic_computer, (share.isFavorite(d.fingerprint) ? "★ " : "") + d.alias,
                    () -> send(d, items));
        }
        for (Device d : share.favorites()) {
            if (!listed.contains(d.fingerprint)) {
                m.add(R.drawable.ic_star, d.alias + " (not seen)", () -> send(d, items));
            }
        }
        m.divider();
        m.add(R.drawable.ic_search, "Find devices…", () -> host.showLocalSend(items));
        m.add("Enter IP address…", () -> enterAddress(d -> send(d, items)));
        return m;
    }

    void enterAddress(java.util.function.Consumer<Device> found) {
        Ui.input(host, "IP address of the other device", "", address -> {
            if (address.isEmpty()) return;
            QUICK.execute(() -> {
                try {
                    Device peer = app().share().find(address);
                    main.post(() -> found.accept(peer));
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

    void send(Device peer, List<Loc> items) {
        if (items.isEmpty()) return;
        QUICK.execute(() -> {
            Device device = peer;
            // A favorite that hasn't announced itself is looked for at its last address.
            boolean seen = false;
            for (Device d : app().share().peers()) {
                if (d.fingerprint.equals(peer.fingerprint)) {
                    device = d;
                    seen = true;
                }
            }
            if (!seen) {
                try {
                    Device found = app().share().find(peer.ip + ":" + peer.port);
                    if (!found.fingerprint.equals(peer.fingerprint)) {
                        throw new IOException("A different device now has that address");
                    }
                    device = found;
                } catch (IOException | RuntimeException e) {
                    String why = String.valueOf(e.getMessage());
                    main.post(() -> {
                        if (!host.isDestroyed()) Ui.message(host, "Couldn't reach " + peer.alias, why);
                    });
                    return;
                }
            }
            for (Map.Entry<String, List<String>> group : byStorage(items).entrySet()) {
                Fs fs = places().fs(group.getKey());
                if (fs != null) app().share().send(device, fs, group.getValue());
            }
        });
        Ui.toast(host, "Sending " + describe(items) + " to " + peer.alias);
    }

    // ---- Settings and help

    void settingsMenu() {
        Settings s = settings();
        MenuList m = new MenuList();
        m.add("Hidden files: " + (s.showHidden() ? "shown" : "hidden"), this::toggleHidden);
        MenuList hold = new MenuList();
        for (int ms : new int[] {500, 1000, 1500, 2000, 3000}) {
            hold.add(seconds(ms) + (s.holdMillis() == ms ? "  ✓" : ""), () -> s.setHoldMillis(ms));
        }
        m.sub(0, "Hold OK for menu: " + seconds(s.holdMillis()), hold);
        MenuList margin = new MenuList();
        for (int percent : new int[] {0, 3, 5}) {
            String label = percent == 0 ? "None (full screen)" : percent + "% border";
            margin.add(label + (s.margin() == percent ? "  ✓" : ""), () -> {
                s.setMargin(percent);
                host.applySettings();
            });
        }
        m.sub(0, "Screen margin: " + (s.margin() == 0 ? "none" : s.margin() + "%"), margin);
        m.add("Sidebar: " + (s.sidebarNarrow() ? "icons only" : "with names"), () -> {
            s.setSidebarNarrow(!s.sidebarNarrow());
            host.applySettings();
        });
        m.add("LocalSend…", () -> host.showLocalSend(new ArrayList<>()));
        m.add("Quit TV Files", host::quit);
        m.showLarge(host, "Settings");
    }

    private static String seconds(int ms) {
        if (ms == 1000) return "1 second";
        return (ms % 1000 == 0 ? String.valueOf(ms / 1000) : String.valueOf(ms / 1000.0)) + " seconds";
    }

    void help() {
        Ui.message(host, "How to use",
                "REMOTE\n"
                + "OK: open.  Hold OK: actions (the time can be changed in Settings).\n"
                + "Play/Pause: select several (or use the actions menu), then OK adds more. Back clears.\n"
                + "Left/Right: move between the sidebar and panes.  Up from the first row: toolbar and tabs.\n"
                + "Down from the last row: the bar with Undo or Cancel.\n\n"
                + "MOUSE\n"
                + "Double-click: open.  Right-click: menu.  Middle-click a folder: new tab.\n"
                + "Checkboxes, Ctrl-click and Shift-click select.  Drag from empty space draws a box.\n"
                + "Drag moves files; hold Ctrl to copy.  Drop on a folder, pane, tab, drive, the trash\n"
                + "button or a LocalSend device.  Ctrl + wheel changes icon size.\n"
                + "The red X deletes what is selected (to the trash); right-click it, or Shift-click,\n"
                + "to delete for good.  Quit is at the bottom of the sidebar.\n"
                + "In details view, drag a name to move it and drag column edges to resize.\n\n"
                + "KEYBOARD\n"
                + "Ctrl+C, X, V, Z, A, F, T, W.  Ctrl+Shift+N new folder.  F2 rename.  F5 refresh.\n"
                + "Ctrl+D tabs only or two panes.  Ctrl+E compare the panes.  Ctrl+Q quit.\n"
                + "Del trash, Shift+Del delete.  Alt+Enter properties.  Backspace up.  Alt+arrows back and\n"
                + "forward.  Tab switches panes (tabs in the tabs-only view).  Ctrl+Tab next tab.\n"
                + "Type to jump to a name.\n\n"
                + "TABS ONLY VIEW\n"
                + "The toolbar button beside details view switches.  Drop files on a tab to move them;\n"
                + "pause over a tab to open it.  Drag a folder onto + for a new tab.  With a remote,\n"
                + "hold OK and choose Move to tab or Copy to tab.\n\n"
                + "SHARE TO PC\n"
                + "Turn it on in the sidebar, then type the address and PIN shown into the web browser\n"
                + "on your computer.");
    }
}
