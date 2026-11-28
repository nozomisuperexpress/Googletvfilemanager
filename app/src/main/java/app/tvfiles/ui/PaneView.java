package app.tvfiles.ui;

import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;
import app.tvfiles.App;
import app.tvfiles.core.Entry;
import app.tvfiles.core.FileSink;
import app.tvfiles.core.Format;
import app.tvfiles.core.Fs;
import app.tvfiles.core.Json;
import app.tvfiles.core.Loc;
import app.tvfiles.core.PathUtil;
import app.tvfiles.core.Sorter;
import app.tvfiles.core.Trash;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** One side of the screen: its tabs, toolbar, column headings and file view. */
final class PaneView extends LinearLayout {
    private static final ExecutorService LOADER = Executors.newCachedThreadPool();

    private final MainActivity host;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<Tab> tabs = new ArrayList<>();
    private int current;

    private final LinearLayout tabRow;
    private final HorizontalScrollView tabScroll;
    private final TextView places;
    private final TextView path;
    private final TextView sort;
    private final TextView viewMode;
    private final LinearLayout header;
    private final TextView[] headings = new TextView[4];
    private final TextView status;
    final FileView files;

    PaneView(MainActivity host) {
        super(host);
        this.host = host;
        setOrientation(VERTICAL);
        int pad = Ui.dp(host, 3);
        setPadding(pad, pad, pad, pad);

        tabScroll = new HorizontalScrollView(host);
        tabScroll.setHorizontalScrollBarEnabled(false);
        tabRow = new LinearLayout(host);
        tabScroll.addView(tabRow);
        addView(tabScroll);

        LinearLayout bar = new LinearLayout(host);
        bar.setPadding(0, pad, 0, pad);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        places = Ui.button(host, "Places", () -> host.actions().places(this));
        bar.addView(places, Ui.spaced(host, LayoutParams.WRAP_CONTENT));
        bar.addView(Ui.button(host, "Up", this::up), Ui.spaced(host, LayoutParams.WRAP_CONTENT));
        path = Ui.text(host, "", 12, Ui.DIM);
        path.setEllipsize(TextUtils.TruncateAt.START);
        bar.addView(path, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
        sort = Ui.button(host, "Sort", () -> host.actions().sortMenu(this));
        viewMode = Ui.button(host, "View", () -> host.actions().viewMenu(this));
        bar.addView(sort, Ui.spaced(host, LayoutParams.WRAP_CONTENT));
        bar.addView(viewMode, Ui.spaced(host, LayoutParams.WRAP_CONTENT));
        bar.addView(Ui.button(host, "Menu", () -> host.actions().menu(this, false)));
        addView(bar);

        header = new LinearLayout(host);
        Sorter.Key[] keys = {Sorter.Key.NAME, Sorter.Key.SIZE, Sorter.Key.TYPE, Sorter.Key.DATE};
        int[] widths = {0, FileView.SIZE_DP, FileView.TYPE_DP, FileView.DATE_DP};
        for (int i = 0; i < keys.length; i++) {
            Sorter.Key key = keys[i];
            headings[i] = Ui.button(host, "", () -> sortBy(key));
            headings[i].setTextSize(11);
            headings[i].setGravity(Gravity.START);
            headings[i].setPadding(i == 0 ? Ui.dp(host, 6) : 0, pad, 0, pad);
            header.addView(headings[i], new LayoutParams(Ui.dp(host, widths[i]), LayoutParams.WRAP_CONTENT,
                    i == 0 ? 1 : 0));
        }
        addView(header);

        files = new FileView(host, this);
        addView(files, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1));

        status = Ui.text(host, "", 11, Ui.DIM);
        status.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        status.setPadding(pad * 2, pad, pad, 0);
        addView(status);
    }

    // ---- Tabs

    Tab tab() { return tabs.get(current); }

    Fs fs() { return App.get().places().fs(tab().loc.fs); }

    void restore(Map<String, Object> saved) {
        Loc home = App.get().places().home();
        tabs.clear();
        if (saved != null && saved.get("tabs") instanceof List) {
            for (Object o : (List<?>) saved.get("tabs")) {
                if (o instanceof Map) tabs.add(Tab.restore(Json.object(o), home));
            }
        }
        if (tabs.isEmpty()) tabs.add(new Tab(home));
        current = saved == null ? 0 : (int) Math.max(0, Math.min(tabs.size() - 1, Json.number(saved, "active", 0)));
        rebuild();
    }

    Map<String, Object> save() {
        List<Object> list = new ArrayList<>();
        for (Tab t : tabs) list.add(t.save());
        return Json.map("active", current, "tabs", list);
    }

    void newTab() {
        tabs.add(current + 1, tab().copy());
        select(current + 1);
        files.requestFocus();
    }

    void select(int index) {
        current = Math.max(0, Math.min(tabs.size() - 1, index));
        rebuild();
        reload();
    }

    void close(int index) {
        if (tabs.size() <= 1) return;
        tabs.remove(index);
        if (current > index || current >= tabs.size()) current--;
        rebuild();
        reload();
        files.requestFocus();
    }

    int tabCount() { return tabs.size(); }
    int currentTab() { return current; }
    Loc tabLoc(int index) { return tabs.get(index).loc; }

    /** The tab chip under a screen position, or -1. */
    int tabAt(float rawX, float rawY) {
        if (!contains(tabScroll, rawX, rawY)) return -1;
        for (int i = 0; i < tabRow.getChildCount(); i++) {
            View child = tabRow.getChildAt(i);
            if (child.getTag() instanceof Integer && contains(child, rawX, rawY)) return (Integer) child.getTag();
        }
        return -1;
    }

    static boolean contains(View v, float rawX, float rawY) {
        int[] at = new int[2];
        v.getLocationOnScreen(at);
        return v.isShown() && rawX >= at[0] && rawX < at[0] + v.getWidth()
                && rawY >= at[1] && rawY < at[1] + v.getHeight();
    }

    void showDropTab(int index) {
        for (int i = 0; i < tabRow.getChildCount(); i++) {
            View child = tabRow.getChildAt(i);
            if (child.getTag() instanceof Integer) child.setHovered((Integer) child.getTag() == index);
        }
    }

    private void rebuildTabs() {
        int focused = -1;
        for (int i = 0; i < tabRow.getChildCount(); i++) if (tabRow.getChildAt(i).isFocused()) focused = i;
        tabRow.removeAllViews();
        for (int i = 0; i < tabs.size(); i++) {
            int index = i;
            TextView chip = Ui.button(host, App.get().places().title(tabs.get(i).loc), () -> {
                if (index == current) host.actions().tabMenu(this, index);
                else select(index);
            });
            chip.setMaxWidth(Ui.dp(host, 150));
            chip.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            chip.setTag(index);
            if (i == current) {
                chip.setBackground(Ui.states(host, 0xFF35518A));
            }
            chip.setOnLongClickListener(v -> {
                host.actions().tabMenu(this, index);
                return true;
            });
            chip.setOnGenericMotionListener((v, e) -> {
                if (e.getActionMasked() != MotionEvent.ACTION_BUTTON_PRESS) return false;
                if (e.getActionButton() == MotionEvent.BUTTON_TERTIARY) {
                    main.post(() -> close(index));
                    return true;
                }
                if (e.getActionButton() == MotionEvent.BUTTON_SECONDARY) {
                    host.actions().tabMenu(this, index);
                    return true;
                }
                return false;
            });
            tabRow.addView(chip, Ui.spaced(host, LayoutParams.WRAP_CONTENT));
            if (i == current && tabs.size() > 1) {
                tabRow.addView(Ui.button(host, "✕", () -> close(index)),
                        Ui.spaced(host, LayoutParams.WRAP_CONTENT));
            }
        }
        tabRow.addView(Ui.button(host, "+", this::newTab));
        if (focused >= 0) {
            View again = tabRow.getChildAt(Math.min(focused, tabRow.getChildCount() - 1));
            main.post(again::requestFocus);
        }
    }

    /** Refreshes everything that depends on the current tab. */
    private void rebuild() {
        rebuildTabs();
        Tab t = tab();
        path.setText(App.get().places().describe(t.loc));
        sort.setText("Sort: " + label(t.sort) + (t.ascending ? " ↑" : " ↓"));
        viewMode.setText(t.grid ? "Icons" : "Details");
        header.setVisibility(t.grid ? GONE : VISIBLE);
        Sorter.Key[] keys = {Sorter.Key.NAME, Sorter.Key.SIZE, Sorter.Key.TYPE, Sorter.Key.DATE};
        for (int i = 0; i < keys.length; i++) {
            headings[i].setText(label(keys[i]) + (keys[i] == t.sort ? t.ascending ? " ↑" : " ↓" : ""));
        }
        files.refresh(true);
        updateStatus();
    }

    static String label(Sorter.Key key) {
        switch (key) {
            case SIZE: return "Size";
            case DATE: return "Date";
            case TYPE: return "Type";
            default: return "Name";
        }
    }

    // ---- Display settings

    void sortBy(Sorter.Key key) {
        Tab t = tab();
        if (t.sort == key) t.ascending = !t.ascending;
        else {
            t.sort = key;
            t.ascending = true;
        }
        List<Entry> items = new ArrayList<>(t.selection.items());
        items.sort(Sorter.comparator(t.sort, t.ascending));
        t.selection.setItems(items);
        rebuild();
    }

    void toggleView() {
        tab().grid = !tab().grid;
        rebuild();
    }

    void resize(int steps) {
        tab().resize(steps);
        files.refresh(true);
    }

    // ---- Navigation and loading

    void navigate(Loc loc, String focus) {
        Tab t = tab();
        Entry at = t.selection.cursorEntry();
        if (at != null) t.remembered.put(t.loc, at.name);
        t.loc = loc;
        t.selection.clear();
        t.selection.setItems(new ArrayList<>());
        t.scroll = 0;
        rebuild();
        load(t, focus != null ? focus : t.remembered.get(loc));
    }

    boolean canGoUp() { return !App.get().places().isRoot(tab().loc); }

    void up() {
        Loc loc = tab().loc;
        if (canGoUp()) navigate(loc.parent(), PathUtil.name(loc.path));
    }

    void reload() { load(tab(), null); }

    private void load(Tab t, String focus) {
        int generation = ++t.generation;
        Loc loc = t.loc;
        Fs fs = App.get().places().fs(loc.fs);
        boolean hidden = App.get().settings().showHidden();
        t.loading = true;
        t.error = null;
        files.invalidate();
        LOADER.execute(() -> {
            List<Entry> items = new ArrayList<>();
            String error = null;
            try {
                if (fs == null) throw new IOException("This network share was removed. Choose Places.");
                for (Entry e : fs.list(loc.path)) {
                    if (e.name.equals(Trash.DIR) || FileSink.isTempName(e.name)) continue;
                    if (hidden || !e.name.startsWith(".")) items.add(e);
                }
            } catch (IOException | RuntimeException | LinkageError e) {
                error = e.getMessage() == null ? "Can't open this folder" : e.getMessage();
            }
            String problem = error;
            main.post(() -> {
                if (generation != t.generation) return;
                t.loading = false;
                t.error = problem;
                items.sort(Sorter.comparator(t.sort, t.ascending));
                t.selection.setItems(items);
                if (focus != null) t.selection.focus(focus);
                if (tabs.contains(t) && tab() == t) {
                    files.refresh(true);
                    updateStatus();
                }
            });
        });
    }

    void updateStatus() {
        Tab t = tab();
        long bytes = 0;
        int selected = t.selection.count();
        for (int i = 0; i < t.selection.items().size(); i++) {
            if (t.selection.isSelected(i)) bytes += t.selection.items().get(i).size;
        }
        Entry at = t.selection.cursorEntry();
        String text = selected > 1 || t.selection.marking()
                ? selected + " selected, " + Format.size(bytes) + (t.selection.marking() ? " (Back to clear)" : "")
                : at == null ? "" : t.selection.items().size() + " items  •  " + at.name
                        + (at.dir ? "" : "  " + Format.size(at.size));
        status.setText(text);
    }

    // ---- Focus

    void focusToolbar() { places.requestFocus(); }

    void setActive(boolean active) {
        setBackgroundColor(active ? 0xFF1F3A66 : Ui.BG);
    }
}
