package app.tvfiles.ui;

import android.graphics.drawable.Drawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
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
        b.append(App.get().settings().sidebarNarrow());
        for (Places.Volume v : volumes) b.append('\n').append(v.path).append(v.name);
        for (Settings.Share s : App.get().settings().shares()) b.append('\n').append(s.id).append(s.label());
        for (Device d : App.get().share().peers()) b.append('\n').append(d.fingerprint).append(d.alias);
        return b.toString();
    }

    void rebuild() {
        volumes = App.get().places().volumes();
        signature = current();
        int focused = -1;
        for (int i = 0; i < list.getChildCount(); i++) if (list.getChildAt(i).isFocused()) focused = i;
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

        heading("Drives");
        for (Places.Volume v : volumes) {
            Loc root = new Loc(LocalFs.ID, v.path);
            View row = row(R.drawable.ic_drive, v.name, v.path, () -> go(root),
                    () -> placeMenu(root, v.name, null));
            targets.add(new Target(root, null, row));
        }

        heading("Network");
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

        if (focused >= 0) {
            View again = list.getChildAt(Math.min(focused, list.getChildCount() - 1));
            main.post(again::requestFocus);
        }
        refreshSpace();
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
        m.add(R.drawable.ic_copy_other, "Open in other pane", () -> host.other(pane).navigate(loc, null));
        if (share != null) {
            m.divider();
            m.add(R.drawable.ic_rename, "Edit share…", () -> NetworkUi.edit(host, share));
            m.add(R.drawable.ic_delete_forever, "Remove share", () -> NetworkUi.remove(host, share));
        }
        host.showMenu(m, title);
    }

    private void heading(String text) {
        if (App.get().settings().sidebarNarrow() || text.isEmpty()) {
            View line = new View(host);
            line.setBackgroundColor(0xFF2A303B);
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(host, 1));
            p.setMargins(Ui.dp(host, 4), Ui.dp(host, 4), Ui.dp(host, 4), Ui.dp(host, 4));
            list.addView(line, p);
            return;
        }
        TextView t = Ui.text(host, text, 10, Ui.DIM);
        t.setPadding(Ui.dp(host, 6), Ui.dp(host, 8), 0, Ui.dp(host, 2));
        list.addView(t);
    }

    private Drawable background() {
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[] {android.R.attr.state_selected}, Ui.round(host, 0xFF2E6B47));
        s.addState(new int[] {android.R.attr.state_focused}, Ui.round(host, Ui.FOCUS));
        s.addState(new int[] {android.R.attr.state_hovered}, Ui.round(host, Ui.HOVER));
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
