package app.tvfiles.ui;

import android.graphics.drawable.Drawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import app.tvfiles.App;
import app.tvfiles.Places;
import app.tvfiles.R;
import app.tvfiles.Settings;
import app.tvfiles.core.Format;
import app.tvfiles.core.Fs;
import app.tvfiles.core.Loc;
import app.tvfiles.core.LocalFs;
import app.tvfiles.localsend.Device;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** The column of places down the left: drives, network shares, LocalSend and settings. */
final class Sidebar extends ScrollView {
    /** A row that files can be dropped on: a folder or a device. */
    static final class Target {
        final Loc folder;
        final Device device;
        final View row;

        private Target(Loc folder, Device device, View row) {
            this.folder = folder;
            this.device = device;
            this.row = row;
        }
    }

    /** Marks the icons of the apps block. */
    private static final Object APP = new Object();
    private static final ExecutorService SPACE = Executors.newCachedThreadPool();

    private final MainActivity host;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final LinearLayout list;
    private final List<Target> targets = new ArrayList<>();
    /** Right-click actions of the rows, for TVs that report that button as a key. */
    private final Map<View, Runnable> menus = new HashMap<>();
    private final Map<String, TextView> subtitles = new HashMap<>();
    private final Map<String, String> space = new HashMap<>();
    private final Set<String> asking = new HashSet<>();
    private List<Places.Volume> volumes = new ArrayList<>();
    private List<Apps.Info> apps = new ArrayList<>();
    private static final int APPS_ACROSS = 4;
    private String signature = "";
    private long checked;
    private long spaceAsked;

    Sidebar(MainActivity host) {
        super(host);
        this.host = host;
        setBackgroundColor(0xFF12141A);
        setVerticalScrollBarEnabled(false);
        list = new LinearLayout(host);
        list.setOrientation(LinearLayout.VERTICAL);
        int pad = Ui.dp(host, 3);
        list.setPadding(pad, pad, pad, pad);
        addView(list);
    }

    /** Rebuilds if the drives, shares or nearby devices have changed. */
    void update() {
        long now = SystemClock.uptimeMillis();
        if (now - checked > 1500) {
            checked = now;
            volumes = App.get().places().volumes();
            if (!current().equals(signature)) rebuild();
        }
        if (now - spaceAsked > 30000) refreshSpace();
    }

    private String current() {
        StringBuilder b = new StringBuilder();
        b.append(App.get().settings().sidebarNarrow()).append(App.get().web().on())
                .append(App.get().settings().folderSizes());
        for (Places.Volume v : volumes) b.append('\n').append(v.path).append(v.name);
        for (Settings.Share s : App.get().settings().shares()) b.append('\n').append(s.id).append(s.label());
        for (Device d : App.get().share().peers()) b.append('\n').append(d.fingerprint).append(d.alias);
        for (Apps.Info a : apps) b.append('\n').append(a.id).append(a.label);
        return b.toString();
    }

    /** Looks again at which of the chosen apps are installed. */
    void appsChanged() {
        apps = Apps.chosen(host);
        if (!current().equals(signature)) rebuild();
    }

    void rebuild() {
        volumes = App.get().places().volumes();
        signature = current();
        int focused = -1;
        for (int i = 0; i < list.getChildCount(); i++) if (list.getChildAt(i).hasFocus()) focused = i;
        list.removeAllViews();
        targets.clear();
        menus.clear();
        subtitles.clear();
        boolean narrow = App.get().settings().sidebarNarrow();

        row(R.drawable.ic_sidebar, narrow ? "Show names" : "Hide names", null, () -> {
            App.get().settings().setSidebarNarrow(!narrow);
            host.applySettings();
        }, null);
        row(R.drawable.ic_home, "Home", null,
                () -> go(App.get().places().home()), () -> placeMenu(App.get().places().home(), "Home", null));
        boolean comparing = host.compare() != null && host.compare().on();
        row(R.drawable.ic_compare, comparing ? "Stop comparing" : "Compare panes", null,
                () -> host.compare().toggle(), null);

        heading("Drives");
        for (Places.Volume v : volumes) {
            Loc root = new Loc(LocalFs.ID, v.path);
            View row = row(R.drawable.ic_drive, v.name, v.path, () -> go(root),
                    () -> placeMenu(root, v.name, null));
            targets.add(new Target(root, null, row));
        }
        row(R.drawable.ic_chart, "Storage usage", null,
                () -> StorageScreen.open(host, App.get().places().home()), null);
        boolean sized = App.get().settings().folderSizes();
        row(R.drawable.ic_info, sized ? "Folder sizes: on" : "Folder sizes", null, () -> {
            host.toggleFolderSizes();
            rebuild();
        }, null).setActivated(sized);

        appRows(narrow);

        heading("Network");
        row(R.drawable.ic_computer, App.get().web().on() ? "Share to PC: on" : "Share to PC", null,
                () -> ShareScreen.open(host), null).setActivated(App.get().web().on());
        for (Settings.Share s : App.get().settings().shares()) {
            Loc root = new Loc(s.id, "/");
            View row = row(R.drawable.ic_network, s.label(), s.id, () -> go(root),
                    () -> placeMenu(root, s.label(), s));
            targets.add(new Target(root, null, row));
        }
        row(R.drawable.ic_search, "Find computers…", null, () -> NetworkUi.find(host), null);
        row(R.drawable.ic_add, "Add share…", null, () -> NetworkUi.edit(host, null), null);

        heading("LocalSend");
        row(R.drawable.ic_send, "LocalSend", null, () -> host.showLocalSend(selection()), null);
        for (Device d : App.get().share().peers()) {
            boolean phone = "mobile".equals(d.type);
            View row = row(phone ? R.drawable.ic_phone : R.drawable.ic_computer, d.alias, null, () -> {
                List<Loc> files = selection();
                if (files.isEmpty()) host.showLocalSend(files);
                else host.actions().send(d, files);
            }, null);
            targets.add(new Target(null, d, row));
        }

        heading("");
        row(R.drawable.ic_settings, "Settings", null, () -> host.actions().settingsMenu(), null);
        row(R.drawable.ic_help, "How to use", null, () -> host.actions().help(), null);
        row(R.drawable.ic_quit, "Quit", null, host::quit, null);

        if (focused >= 0) {
            View again = list.getChildAt(Math.min(focused, list.getChildCount() - 1));
            main.post(again::requestFocus);
        }
        refreshSpace();
    }

    /** The chosen apps as a block of icons; the heading names the one being pointed at. */
    private void appRows(boolean narrow) {
        TextView heading = heading("Apps");
        int across = narrow ? 1 : APPS_ACROSS;
        // The last place in the block is for choosing apps.
        int cells = apps.isEmpty() ? 0 : apps.size() + 1;
        LinearLayout line = null;
        for (int i = 0; i < cells; i++) {
            if (i % across == 0) {
                line = new LinearLayout(host);
                list.addView(line);
            }
            Apps.Info app = i < apps.size() ? apps.get(i) : null;
            String label = app == null ? "Choose apps…" : app.label;
            ImageView icon = new ImageView(host);
            if (app == null) icon.setImageResource(R.drawable.ic_add);
            else icon.setImageDrawable(app.icon);
            int pad = Ui.dp(host, app == null ? 8 : 3);
            icon.setPadding(pad, pad, pad, pad);
            icon.setBackground(background());
            icon.setContentDescription(label);
            icon.setTooltipText(label);
            icon.setTag(APP);
            Runnable menu = app == null ? null : () -> Apps.menu(host, app);
            Ui.holdable(icon, app == null ? () -> Apps.choose(host) : () -> Apps.open(host, app.id),
                    menu, null);
            if (menu != null) menus.put(icon, menu);
            if (heading != null) {
                View.OnFocusChangeListener name = (v, has) -> heading.setText(has ? label : "Apps");
                icon.setOnFocusChangeListener(name);
                icon.setOnHoverListener((v, event) -> {
                    if (event.getActionMasked() == MotionEvent.ACTION_HOVER_ENTER) heading.setText(label);
                    if (event.getActionMasked() == MotionEvent.ACTION_HOVER_EXIT) heading.setText("Apps");
                    return false;
                });
            }
            LinearLayout.LayoutParams p = narrow
                    ? new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(host, 32))
                    : new LinearLayout.LayoutParams(0, Ui.dp(host, 36), 1);
            line.addView(icon, p);
        }
        // Empty places keep the icons of a short last line the same size.
        while (!narrow && line != null && line.getChildCount() < across) {
            line.addView(new View(host), new LinearLayout.LayoutParams(0, 1, 1));
        }
        if (cells == 0) row(R.drawable.ic_add, "Add apps…", null, () -> Apps.choose(host), null);
    }

    /** The files explicitly selected in the active pane. */
    private List<Loc> selection() {
        PaneView pane = host.activePane();
        List<Loc> out = new ArrayList<>();
        if (pane.tab().selection.count() > 0) {
            for (app.tvfiles.core.Entry e : pane.tab().selection.targets()) out.add(e.at(pane.tab().loc));
        }
        return out;
    }

    private void go(Loc loc) {
        PaneView pane = host.activePane();
        pane.navigate(loc, null);
        pane.files.requestFocus();
    }

    private void placeMenu(Loc loc, String title, Settings.Share share) {
        PaneView pane = host.activePane();
        MenuList m = new MenuList();
        m.add(R.drawable.ic_open, "Open", () -> go(loc)).bold();
        m.add(R.drawable.ic_tab_new, "Open in new tab", () -> pane.newTab(loc));
        m.add(R.drawable.ic_chart, "Storage breakdown", () -> StorageScreen.open(host, loc));
        if (!host.single()) {
            m.add(R.drawable.ic_copy_other, "Open in other pane", () -> host.other(pane).navigate(loc, null));
        }
        if (share != null) {
            m.divider();
            m.add(R.drawable.ic_rename, "Edit share…", () -> NetworkUi.edit(host, share));
            m.add(R.drawable.ic_delete_forever, "Remove share", () -> NetworkUi.remove(host, share));
        }
        host.showMenu(m, title);
    }

    /** Adds a section title and returns it, or a dividing line when there is no room for words. */
    private TextView heading(String text) {
        if (App.get().settings().sidebarNarrow() || text.isEmpty()) {
            View line = new View(host);
            line.setBackgroundColor(0xFF2A303B);
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(host, 1));
            p.setMargins(Ui.dp(host, 4), Ui.dp(host, 4), Ui.dp(host, 4), Ui.dp(host, 4));
            list.addView(line, p);
            return null;
        }
        TextView t = Ui.text(host, text, 10, Ui.DIM);
        t.setEllipsize(TextUtils.TruncateAt.END);
        t.setPadding(Ui.dp(host, 6), Ui.dp(host, 8), 0, Ui.dp(host, 2));
        list.addView(t);
        return t;
    }

    private Drawable background() {
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[] {android.R.attr.state_selected}, Ui.round(host, 0xFF2E6B47));
        s.addState(new int[] {android.R.attr.state_focused}, Ui.round(host, Ui.FOCUS));
        s.addState(new int[] {android.R.attr.state_hovered}, Ui.round(host, Ui.HOVER));
        // Something that is switched on.
        s.addState(new int[] {android.R.attr.state_activated}, Ui.round(host, 0xFF24563A));
        s.addState(new int[] {}, Ui.round(host, 0));
        return s;
    }

    /** Adds a row; spaceKey, if given, names the storage whose free space is shown under it. */
    private View row(int icon, String title, String spaceKey, Runnable tap, Runnable menu) {
        boolean narrow = App.get().settings().sidebarNarrow();
        LinearLayout row = new LinearLayout(host);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(host, 6), Ui.dp(host, 4), Ui.dp(host, 4), Ui.dp(host, 4));
        row.setMinimumHeight(Ui.dp(host, 30));
        row.setBackground(background());
        row.setContentDescription(title);
        ImageView picture = new ImageView(host);
        picture.setImageResource(icon);
        row.addView(picture, new LinearLayout.LayoutParams(Ui.dp(host, 18), Ui.dp(host, 18)));
        if (narrow) {
            row.setTooltipText(title);
        } else {
            LinearLayout words = new LinearLayout(host);
            words.setOrientation(LinearLayout.VERTICAL);
            words.setPadding(Ui.dp(host, 7), 0, 0, 0);
            TextView name = Ui.text(host, title, 12, Ui.TEXT);
            name.setEllipsize(TextUtils.TruncateAt.END);
            words.addView(name);
            if (spaceKey != null) {
                String known = space.get(spaceKey);
                TextView free = Ui.text(host, known == null ? "…" : known, 10, Ui.DIM);
                words.addView(free);
                subtitles.put(spaceKey, free);
            }
            row.addView(words, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        }
        Ui.holdable(row, tap, menu, null);
        if (menu != null) menus.put(row, menu);
        list.addView(row, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        return row;
    }

    // ---- Free space

    /** Asks each drive and share how much room it has. A sleeping computer can take a while. */
    void refreshSpace() {
        spaceAsked = SystemClock.uptimeMillis();
        for (Places.Volume v : volumes) ask(v.path, LocalFs.ID, v.path);
        for (Settings.Share s : App.get().settings().shares()) ask(s.id, s.id, "/");
    }

    private void ask(String key, String storage, String path) {
        if (!asking.add(key)) return;
        SPACE.execute(() -> {
            long free = -1;
            try {
                Fs fs = App.get().places().fs(storage);
                if (fs != null) free = fs.freeSpace(path);
            } catch (RuntimeException | LinkageError ignored) {
                // Shown as unavailable.
            }
            String text = free >= 0 ? Format.size(free) + " free"
                    : LocalFs.ID.equals(storage) ? "" : "not reachable";
            main.post(() -> {
                asking.remove(key);
                space.put(key, text);
                TextView view = subtitles.get(key);
                if (view != null) view.setText(text);
            });
        });
    }

    // ---- Focus and pointer

    void focusIn() {
        if (list.getChildCount() > 1) list.getChildAt(1).requestFocus();
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getKeyCode() == KeyEvent.KEYCODE_DPAD_RIGHT) {
            View at = findFocus();
            // Within the block of apps, Right moves along the line before leaving.
            if (at != null && at.getTag() == APP) {
                ViewGroup line = (ViewGroup) at.getParent();
                View next = line.getChildAt(line.indexOfChild(at) + 1);
                if (next != null && next.getTag() == APP) {
                    if (event.getAction() == KeyEvent.ACTION_DOWN) next.requestFocus();
                    return true;
                }
            }
            if (event.getAction() == KeyEvent.ACTION_DOWN) host.focusFiles();
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    Target targetAt(float rawX, float rawY) {
        if (!PaneView.contains(this, rawX, rawY)) return null;
        for (Target t : targets) if (PaneView.contains(t.row, rawX, rawY)) return t;
        return null;
    }

    void showDrop(Target target) {
        for (Target t : targets) t.row.setSelected(target != null && t.row == target.row);
    }

    void contextAt(float rawX, float rawY) {
        if (!PaneView.contains(this, rawX, rawY)) return;
        for (Map.Entry<View, Runnable> row : menus.entrySet()) {
            if (PaneView.contains(row.getKey(), rawX, rawY)) {
                row.getValue().run();
                return;
            }
        }
    }
}
