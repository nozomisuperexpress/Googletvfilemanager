package app.tvfiles.ui;

import android.content.Context;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import app.tvfiles.App;
import app.tvfiles.Places;
import app.tvfiles.R;
import app.tvfiles.core.Entry;
import app.tvfiles.core.FileSink;
import app.tvfiles.core.Finder;
import app.tvfiles.core.Format;
import app.tvfiles.core.Fs;
import app.tvfiles.core.Json;
import app.tvfiles.core.Loc;
import app.tvfiles.core.LocalFs;
import app.tvfiles.core.PathUtil;
import app.tvfiles.core.Progress;
import app.tvfiles.core.Sizes;
import app.tvfiles.core.Sorter;
import app.tvfiles.core.Trash;
import app.tvfiles.core.Usage;
import app.tvfiles.core.Virtual;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * One side of the screen: its tabs, toolbar, folder path, column headings and file view. In the
 * tabs-only view the first one fills the width and holds every tab.
 */
final class PaneView extends LinearLayout {
    private static final ExecutorService LOADER = Executors.newCachedThreadPool();
    private static long shownCount;

    private final MainActivity host;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<Tab> tabs = new ArrayList<>();
    private int current;

    private final LinearLayout tabRow;
    private final HorizontalScrollView tabScroll;
    private final ImageView back, forward, up, newFolder, delete, iconsView, detailsView, search, trash;
    private final ImageView layoutButton;
    private final List<ImageView> buttons = new ArrayList<>();
    private ImageView addTab;
    private ImageView lastToolbar;
    private final LinearLayout crumbRow;
    private final HorizontalScrollView crumbScroll;
    private final TextView emptyTrash;
    private final HeaderView header;
    private final FrameLayout holder;
    private final TextView status;
    final FileView files;

    private EditText editor;
    private Entry editing;
    private Loc editingFolder;
    private String pendingRename;
    private boolean isActive;

    PaneView(MainActivity host) {
        super(host);
        this.host = host;
        setOrientation(VERTICAL);
        int line = Math.max(1, Ui.dp(host, 1.5f));
        setPadding(line, line, line, line);
        setBackgroundColor(Ui.BG);

        tabScroll = new HorizontalScrollView(host);
        tabScroll.setHorizontalScrollBarEnabled(false);
        tabScroll.setBackgroundColor(Ui.BG);
        tabRow = new LinearLayout(host);
        tabRow.setGravity(Gravity.BOTTOM);
        tabScroll.addView(tabRow);
        addView(tabScroll);

        // The buttons share the width, so all of them are always in view.
        LinearLayout bar = new LinearLayout(host);
        bar.setBackgroundColor(Ui.BAR);
        bar.setPadding(line * 2, line * 2, line * 2, 0);
        tool(bar, R.drawable.ic_home, "Home", () -> navigate(App.get().places().home(), null));
        back = tool(bar, R.drawable.ic_back, "Back", this::back);
        forward = tool(bar, R.drawable.ic_forward, "Forward", this::forward);
        up = tool(bar, R.drawable.ic_up, "Up", this::up);
        newFolder = tool(bar, R.drawable.ic_new_folder, "New folder", () -> host.actions().newFolder(this));
        delete = tool(bar, R.drawable.ic_delete, "Delete", () -> host.actions().deleteButton(this,
                (host.metaState() & android.view.KeyEvent.META_SHIFT_ON) != 0));
        Ui.holdable(delete, () -> {
            lastToolbar = delete;
            host.actions().deleteButton(this, (host.metaState() & android.view.KeyEvent.META_SHIFT_ON) != 0);
        }, () -> host.actions().deleteMenu(this), null);
        divider(bar);
        tool(bar, R.drawable.ic_zoom_out, "Smaller icons", () -> resize(-1));
        tool(bar, R.drawable.ic_zoom_in, "Larger icons", () -> resize(1));
        iconsView = tool(bar, R.drawable.ic_grid, "Icon view", () -> setGrid(true));
        iconsView.setBackground(toggleBackground());
        detailsView = tool(bar, R.drawable.ic_list, "Details view", () -> setGrid(false));
        detailsView.setBackground(toggleBackground());
        // Its picture is of the view it changes to.
        layoutButton = tool(bar, R.drawable.ic_tabs, "Tabs only view", () -> host.setSingle(!host.single()));
        divider(bar);
        search = tool(bar, R.drawable.ic_search, "Search", () -> host.actions().search(this));
        tool(bar, R.drawable.ic_sort, "Sort", () -> host.actions().sortMenu(this));
        trash = tool(bar, R.drawable.ic_trash, "Trash", () -> navigate(Virtual.trash(), null));
        tool(bar, R.drawable.ic_menu, "Menu", () -> host.actions().toolbarMenu(this));
        addView(bar);

        LinearLayout pathLine = new LinearLayout(host);
        pathLine.setBackgroundColor(Ui.BAR);
        pathLine.setGravity(Gravity.CENTER_VERTICAL);
        pathLine.setPadding(line * 2, 0, line * 2, line * 2);
        crumbScroll = new HorizontalScrollView(host);
        crumbScroll.setHorizontalScrollBarEnabled(false);
        crumbRow = new LinearLayout(host);
        crumbRow.setGravity(Gravity.CENTER_VERTICAL);
        crumbScroll.addView(crumbRow);
        pathLine.addView(crumbScroll, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
        emptyTrash = Ui.button(host, "Empty trash", () -> host.actions().emptyTrash());
        emptyTrash.setTextSize(11);
        emptyTrash.setPadding(Ui.dp(host, 8), Ui.dp(host, 2), Ui.dp(host, 8), Ui.dp(host, 2));
        pathLine.addView(emptyTrash);
        addView(pathLine);

        header = new HeaderView(host, this);
        addView(header);

        holder = new FrameLayout(host);
        files = new FileView(host, this);
        holder.addView(files);
        addView(holder, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1));

        status = Ui.text(host, "", 11, Ui.DIM);
        status.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        status.setBackgroundColor(Ui.PANEL);
        status.setPadding(Ui.dp(host, 6), Ui.dp(host, 2), Ui.dp(host, 6), Ui.dp(host, 2));
        addView(status);
    }

    private ImageView tool(LinearLayout bar, int icon, String label, Runnable action) {
        ImageView[] button = new ImageView[1];
        button[0] = Ui.icon(getContext(), icon, label, () -> {
            lastToolbar = button[0];
            action.run();
        });
        bar.addView(button[0], new LayoutParams(0, Ui.dp(getContext(), 30), 1));
        buttons.add(button[0]);
        return button[0];
    }

    private void divider(LinearLayout bar) {
        View line = new View(getContext());
        line.setBackgroundColor(0xFF414958);
        LayoutParams p = new LayoutParams(Math.max(1, Ui.dp(getContext(), 1)), Ui.dp(getContext(), 18));
        p.gravity = Gravity.CENTER_VERTICAL;
        p.setMargins(Ui.dp(getContext(), 1), 0, Ui.dp(getContext(), 1), 0);
        bar.addView(line, p);
    }

    /** The background of a button that stays lit while its choice is in effect. */
    private Drawable toggleBackground() {
        Context c = getContext();
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[] {android.R.attr.state_pressed}, Ui.round(c, Ui.ACCENT));
        s.addState(new int[] {android.R.attr.state_focused}, Ui.round(c, Ui.FOCUS));
        GradientDrawable on = Ui.round(c, 0xFF354A6E);
        on.setStroke(Math.max(1, Ui.dp(c, 1)), Ui.ACCENT);
        s.addState(new int[] {android.R.attr.state_activated}, on);
        s.addState(new int[] {android.R.attr.state_hovered}, Ui.round(c, Ui.HOVER));
        s.addState(new int[] {}, Ui.round(c, 0));
        return s;
    }

    private static void dim(View v, boolean available) {
        v.setAlpha(available ? 1f : 0.35f);
    }

    // ---- Tabs

    Tab tab() { return tabs.get(current); }

    /** The storage of the folder shown, or null for gathered lists and removed shares. */
    Fs fs() { return App.get().places().fs(tab().loc.fs); }

    /** Fits the toolbar and tabs to one pane across the screen, or two side by side. */
    void arrange(boolean single) {
        for (ImageView b : buttons) {
            // Buttons stretched across the whole screen would be far apart.
            LayoutParams p = (LayoutParams) b.getLayoutParams();
            p.width = single ? Ui.dp(getContext(), 38) : 0;
            p.weight = single ? 0 : 1;
            b.setLayoutParams(p);
        }
        String label = single ? "Two panes" : "Tabs only view";
        layoutButton.setImageResource(single ? R.drawable.ic_panes : R.drawable.ic_tabs);
        layoutButton.setContentDescription(label);
        layoutButton.setTooltipText(label);
        rebuildTabs();
    }

    /** Takes in the other pane's tabs, for the tabs-only view. */
    void merge(PaneView from, boolean showTheirs) {
        endRename(true);
        from.endRename(true);
        for (Tab t : tabs) t.side = 0;
        Tab shown = showTheirs ? from.tab() : tab();
        for (Tab t : from.tabs) {
            t.side = 1;
            tabs.add(t);
        }
        // A pane always has a tab, even while it is out of sight.
        from.tabs.clear();
        from.tabs.add(shown.copy(shown.loc));
        from.current = 0;
        current = tabs.indexOf(shown);
        rebuild();
        reload();
    }

    /**
     * Gives each pane its own tabs again; the one in view stays in view. Returns true if that
     * is now in the other pane.
     */
    boolean split(PaneView right) {
        endRename(true);
        Tab shown = tab();
        List<Tab> first = new ArrayList<>();
        List<Tab> second = new ArrayList<>();
        for (Tab t : tabs) (t.side == 0 ? first : second).add(t);
        List<Tab> mine = shown.side == 0 ? first : second;
        List<Tab> theirs = shown.side == 0 ? second : first;
        if (theirs.isEmpty()) {
            // The empty side gets the tab seen before this one, or a copy of this one.
            Tab give = latest(mine, shown);
            if (give != null) mine.remove(give);
            else give = shown.copy(shown.loc);
            give.side = 1 - shown.side;
            theirs.add(give);
        }
        adopt(first, shown.side == 0 ? shown : latest(first, null));
        right.adopt(second, shown.side == 1 ? shown : latest(second, null));
        return shown.side == 1;
    }

    private static Tab latest(List<Tab> list, Tab except) {
        Tab best = null;
        for (Tab t : list) if (t != except && (best == null || t.seen > best.seen)) best = t;
        return best;
    }

    private void adopt(List<Tab> list, Tab shown) {
        tabs.clear();
        tabs.addAll(list);
        current = tabs.indexOf(shown);
        rebuild();
        reload();
    }

    /** The folders open in tabs, other than the one given, that files can be put into. */
    List<Loc> tabFolders(Loc except) {
        List<Loc> out = new ArrayList<>();
        for (Tab t : tabs) {
            if (!Virtual.isVirtual(t.loc) && !Virtual.insideTrash(t.loc) && !t.loc.equals(except)
                    && !out.contains(t.loc)) {
                out.add(t.loc);
            }
        }
        return out;
    }

    /** Moves along the tabs, going round at the ends. */
    void cycle(int step) {
        if (tabs.size() > 1) select(Math.floorMod(current + step, tabs.size()));
        files.requestFocus();
    }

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

    void newTab() { newTab(tab().loc); }

    void newTab(Loc loc) {
        endRename(true);
        tabs.add(current + 1, tab().copy(loc));
        select(current + 1);
        files.requestFocus();
    }

    void select(int index) {
        endRename(true);
        current = Math.max(0, Math.min(tabs.size() - 1, index));
        rebuild();
        reload();
    }

    void close(int index) {
        if (tabs.size() <= 1 || index < 0 || index >= tabs.size()) return;
        endRename(true);
        Tab closing = tabs.remove(index);
        if (closing.search != null) closing.search.cancel();
        if (current > index || current >= tabs.size()) current--;
        rebuild();
        reload();
        files.requestFocus();
    }

    void closeOthers(int index) {
        Tab keep = tabs.get(index);
        for (Tab t : tabs) if (t != keep && t.search != null) t.search.cancel();
        tabs.clear();
        tabs.add(keep);
        select(0);
        files.requestFocus();
    }

    int tabCount() { return tabs.size(); }
    int currentTab() { return current; }
    Loc tabLoc(int index) { return tabs.get(index).loc; }

    /** The tab under a screen position, or -1. */
    int tabAt(float rawX, float rawY) {
        if (!contains(tabScroll, rawX, rawY)) return -1;
        for (int i = 0; i < tabRow.getChildCount(); i++) {
            View child = tabRow.getChildAt(i);
            if (child.getTag() instanceof Integer && contains(child, rawX, rawY)) return (Integer) child.getTag();
        }
        return -1;
    }

    boolean trashAt(float rawX, float rawY) { return contains(trash, rawX, rawY); }

    boolean addTabAt(float rawX, float rawY) {
        return contains(tabScroll, rawX, rawY) && contains(addTab, rawX, rawY);
    }

    void showDropAddTab(boolean on) {
        addTab.setSelected(on);
        if (on) addTab.setColorFilter(Ui.DROP);
        else addTab.clearColorFilter();
    }

    /** Scrolls the tabs while something is dragged near either end of them. */
    boolean autoScrollTabs(float rawX, float rawY) {
        if (!contains(tabScroll, rawX, rawY)) return false;
        int[] at = new int[2];
        tabScroll.getLocationOnScreen(at);
        float x = rawX - at[0];
        int edge = Ui.dp(getContext(), 36);
        int step = x < edge ? -1 : x > tabScroll.getWidth() - edge ? 1 : 0;
        if (step == 0) return false;
        int before = tabScroll.getScrollX();
        tabScroll.scrollTo(before + step * Ui.dp(getContext(), 8), 0);
        return tabScroll.getScrollX() != before;
    }

    boolean deleteAt(float rawX, float rawY) { return contains(delete, rawX, rawY); }

    static boolean contains(View v, float rawX, float rawY) {
        int[] at = new int[2];
        v.getLocationOnScreen(at);
        return v.isShown() && rawX >= at[0] && rawX < at[0] + v.getWidth()
                && rawY >= at[1] && rawY < at[1] + v.getHeight();
    }

    void showDropTab(int index) {
        for (int i = 0; i < tabRow.getChildCount(); i++) {
            View child = tabRow.getChildAt(i);
            if (child.getTag() instanceof Integer) child.setSelected((Integer) child.getTag() == index);
        }
    }

    void showDropTrash(boolean on) {
        trash.setSelected(on);
        if (on) trash.setColorFilter(Ui.DROP);
        else trash.clearColorFilter();
    }

    /** A tab shape: rounded at the top, flat where it joins the folder below. */
    private Drawable shape(int color) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        float r = Ui.dp(getContext(), 8);
        d.setCornerRadii(new float[] {r, r, r, r, 0, 0, 0, 0});
        return d;
    }

    private Drawable tabBackground(boolean selected) {
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[] {android.R.attr.state_focused}, shape(Ui.FOCUS));
        s.addState(new int[] {android.R.attr.state_selected}, shape(0xFF2E6B47));
        if (selected) {
            s.addState(new int[] {}, shape(Ui.BAR));
        } else {
            s.addState(new int[] {android.R.attr.state_hovered}, shape(Ui.HOVER));
            s.addState(new int[] {}, shape(Ui.TAB));
        }
        return s;
    }

    private void rebuildTabs() {
        Context c = getContext();
        int focused = -1;
        for (int i = 0; i < tabRow.getChildCount(); i++) if (tabRow.getChildAt(i).isFocused()) focused = i;
        tabRow.removeAllViews();
        for (int i = 0; i < tabs.size(); i++) {
            int index = i;
            boolean selected = i == current;
            LinearLayout chip = new LinearLayout(c);
            chip.setGravity(Gravity.CENTER_VERTICAL);
            chip.setPadding(Ui.dp(c, 8), Ui.dp(c, 4), Ui.dp(c, 4), Ui.dp(c, 4));
            chip.setBackground(tabBackground(selected));
            chip.setTag(index);
            ImageView folder = new ImageView(c);
            folder.setImageResource(Virtual.isTrash(tabs.get(i).loc) ? R.drawable.ic_trash
                    : Virtual.isSearch(tabs.get(i).loc) ? R.drawable.ic_search : R.drawable.ic_folder);
            folder.setColorFilter(selected ? 0xFFE9B850 : Ui.DIM);
            chip.addView(folder, new LayoutParams(Ui.dp(c, 14), Ui.dp(c, 14)));
            TextView name = Ui.text(c, App.get().places().title(tabs.get(i).loc), 12,
                    selected ? Ui.TEXT : Ui.DIM);
            name.setMaxWidth(Ui.dp(c, host.single() ? 180 : 110));
            name.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            name.setPadding(Ui.dp(c, 5), 0, Ui.dp(c, 4), 0);
            chip.addView(name);
            if (tabs.size() > 1) {
                // Reached with the mouse; a remote closes tabs from the menu shown by holding OK.
                ImageView close = Ui.icon(c, R.drawable.ic_close, "Close tab", () -> close(index));
                close.setFocusable(false);
                close.setPadding(Ui.dp(c, 3), Ui.dp(c, 3), Ui.dp(c, 3), Ui.dp(c, 3));
                chip.addView(close, new LayoutParams(Ui.dp(c, 18), Ui.dp(c, 18)));
            }
            Ui.holdable(chip, () -> {
                if (index != current) select(index);
            }, () -> host.actions().tabMenu(this, index), () -> close(index));
            LayoutParams p = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            p.setMarginEnd(Ui.dp(c, 2));
            p.topMargin = selected ? 0 : Ui.dp(c, 3);
            tabRow.addView(chip, p);
        }
        addTab = Ui.icon(c, R.drawable.ic_add, "New tab", () -> newTab());
        tabRow.addView(addTab, new LayoutParams(Ui.dp(c, 26), Ui.dp(c, 24)));
        if (focused >= 0) {
            View again = tabRow.getChildAt(Math.min(focused, tabRow.getChildCount() - 1));
            main.post(again::requestFocus);
        }
        main.post(() -> {
            View chip = tabRow.getChildAt(current);
            if (chip == null) return;
            if (chip.getLeft() < tabScroll.getScrollX()) tabScroll.scrollTo(chip.getLeft(), 0);
            else if (chip.getRight() > tabScroll.getScrollX() + tabScroll.getWidth()) {
                tabScroll.scrollTo(chip.getRight() - tabScroll.getWidth(), 0);
            }
        });
    }

    private void rebuildCrumbs() {
        Context c = getContext();
        boolean hadFocus = crumbRow.hasFocus();
        crumbRow.removeAllViews();
        List<Places.Crumb> crumbs = App.get().places().crumbs(tab().loc);
        for (int i = 0; i < crumbs.size(); i++) {
            Places.Crumb crumb = crumbs.get(i);
            boolean last = i == crumbs.size() - 1;
            String child = last ? null : PathUtil.name(crumbs.get(i + 1).loc.path);
            if (i > 0) crumbRow.addView(Ui.text(c, "›", 12, Ui.DIM));
            TextView segment = Ui.button(c, crumb.label, () -> {
                navigate(crumb.loc, child);
                files.requestFocus();
            });
            segment.setBackground(Ui.states(c, 0));
            segment.setTextSize(12);
            segment.setTextColor(last ? Ui.TEXT : Ui.DIM);
            segment.setPadding(Ui.dp(c, 5), Ui.dp(c, 2), Ui.dp(c, 5), Ui.dp(c, 2));
            crumbRow.addView(segment);
        }
        if (hadFocus) files.requestFocus();
        crumbScroll.post(() -> crumbScroll.scrollTo(crumbRow.getWidth(), 0));
    }

    /** Refreshes everything that depends on the current tab. */
    private void rebuild() {
        tab().seen = ++shownCount;
        rebuildTabs();
        rebuildCrumbs();
        Tab t = tab();
        iconsView.setActivated(t.grid);
        detailsView.setActivated(!t.grid);
        header.setVisibility(t.grid ? GONE : VISIBLE);
        header.invalidate();
        emptyTrash.setVisibility(Virtual.isTrash(t.loc) ? VISIBLE : GONE);
        dim(back, t.history.canGoBack());
        dim(forward, t.history.canGoForward());
        dim(up, canGoUp());
        dim(newFolder, !Virtual.isVirtual(t.loc));
        dim(search, !Virtual.isTrash(t.loc));
        files.refresh(false);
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

    boolean comparing() { return host.compare().on() && !Virtual.isVirtual(tab().loc); }

    void redraw() {
        header.invalidate();
        files.invalidate();
    }

    // ---- Display settings

    void sort(Sorter.Key key, boolean ascending) {
        Tab t = tab();
        t.sort = key;
        t.ascending = ascending;
        // While loading, only what has arrived so far can be sorted.
        List<Entry> items = new ArrayList<>(t.loading ? t.selection.items() : t.all);
        order(t, items);
        if (!t.loading) t.all = items;
        t.selection.setItems(host.compare().filter(this, items));
        rebuild();
        files.refresh(true);
    }

    // ---- Folder sizes

    /** What a folder in the list holds, when folder sizes are on and it has been measured. */
    static Usage.Folder measured(Tab t, Entry e) {
        if (!e.dir || e.link || !App.get().settings().folderSizes()) return null;
        return App.get().sizes().get(e.at(t.loc));
    }

    /** An item's size, counting what is inside a measured folder. */
    static long bytes(Tab t, Entry e) {
        Usage.Folder f = measured(t, e);
        return f != null ? f.bytes : e.size;
    }

    private static void order(Tab t, List<Entry> items) {
        // Sizes are read once, as new results may arrive while sorting.
        Map<Entry, Long> sizes = new IdentityHashMap<>();
        if (t.sort == Sorter.Key.SIZE) for (Entry e : items) sizes.put(e, bytes(t, e));
        items.sort(Sorter.comparator(t.sort, t.ascending, e -> sizes.get(e)));
    }

    /** Asks for the folders listed in a tab to be measured. */
    private static void measure(Tab t) {
        if (App.get().settings().folderSizes()) App.get().sizes().want(Sizes.folders(t.loc, t.all));
    }

    private static boolean measuring(Tab t) {
        if (!App.get().settings().folderSizes()) return false;
        for (Loc folder : Sizes.folders(t.loc, t.all)) if (!App.get().sizes().fresh(folder)) return true;
        return false;
    }

    /** Some folder sizes have arrived. */
    void sizesChanged() {
        if (tabs.isEmpty() || !App.get().settings().folderSizes()) return;
        Tab t = tab();
        // Re-ordering waits for the last result, so that items don't keep moving about.
        if (!t.loading && t.sort == Sorter.Key.SIZE && !renaming() && !measuring(t)) {
            List<Entry> items = new ArrayList<>(t.all);
            order(t, items);
            if (!items.equals(t.all)) {
                t.all = items;
                t.selection.setItems(new ArrayList<>(host.compare().filter(this, items)));
                files.refresh(false);
            }
        }
        files.invalidate();
        updateStatus();
    }

    /** Folder sizes have been turned on or off. */
    void sizesToggled() {
        measure(tab());
        sort(tab().sort, tab().ascending);
    }

    void sortBy(Sorter.Key key) {
        Tab t = tab();
        sort(key, t.sort != key || !t.ascending);
    }

    void setGrid(boolean grid) {
        tab().grid = grid;
        rebuild();
        files.refresh(true);
    }

    /** Lists everything, or only what compare mode wants shown. */
    void applyFilter() {
        Tab t = tab();
        if (t.loading) return;
        List<Entry> wanted = host.compare().filter(this, t.all);
        if (wanted.equals(t.selection.items())) return;
        t.selection.setItems(new ArrayList<>(wanted));
        files.refresh(false);
        updateStatus();
    }

    void resize(int steps) {
        tab().resize(steps);
        files.refresh(true);
    }

    // ---- Navigation and loading

    void navigate(Loc loc, String focus) {
        Tab t = tab();
        if (!loc.equals(t.loc)) t.history.visit(t.loc);
        show(loc, focus);
    }

    private void show(Loc loc, String focus) {
        endRename(true);
        Tab t = tab();
        Entry at = t.selection.cursorEntry();
        if (at != null) t.remembered.put(t.loc, at.name);
        t.loc = loc;
        t.selection.clear();
        t.selection.setItems(new ArrayList<>());
        t.all = new ArrayList<>();
        t.scroll = 0;
        t.note = "";
        rebuild();
        load(t, focus != null ? focus : t.remembered.get(loc));
    }

    void back() {
        Loc to = tab().history.back(tab().loc);
        if (to != null) show(to, null);
    }

    void forward() {
        Loc to = tab().history.forward(tab().loc);
        if (to != null) show(to, null);
    }

    boolean canGoUp() { return !App.get().places().isRoot(tab().loc); }

    void up() {
        if (!canGoUp()) return;
        host.compare().goingUp(this);
        upAlone();
    }

    /** Goes up without taking the other pane along. */
    void upAlone() {
        Loc loc = tab().loc;
        if (!canGoUp()) return;
        Loc parent = App.get().places().parent(loc);
        String focus = Virtual.isVirtual(loc) ? null
                : Virtual.isTrash(parent) ? loc.toString() : PathUtil.name(loc.path);
        navigate(parent, focus);
    }

    void reload() { load(tab(), null); }

    void reload(String focus) { load(tab(), focus); }

    private void load(Tab t, String focus) {
        int generation = ++t.generation;
        if (t.search != null) t.search.cancel();
        t.search = null;
        Loc loc = t.loc;
        boolean hidden = App.get().settings().showHidden();
        t.loading = true;
        t.error = null;
        files.invalidate();
        if (Virtual.isSearch(loc)) {
            search(t, generation, hidden, focus);
            return;
        }
        Places places = App.get().places();
        LOADER.execute(() -> {
            List<Entry> items = new ArrayList<>();
            String error = null;
            try {
                if (Virtual.isTrash(loc)) {
                    trashContents(places, items);
                } else {
                    Fs fs = places.fs(loc.fs);
                    if (fs == null) throw new IOException("This network share was removed. Choose another place.");
                    for (Entry e : fs.list(loc.path)) {
                        if (e.name.equals(Trash.DIR) || FileSink.isTempName(e.name)) continue;
                        if (hidden || !e.name.startsWith(".")) items.add(e);
                    }
                }
            } catch (IOException | RuntimeException | LinkageError e) {
                error = e.getMessage() == null ? "Can't open this folder" : e.getMessage();
            }
            String problem = error;
            main.post(() -> loaded(t, generation, items, problem, focus));
        });
    }

    private static void trashContents(Places places, List<Entry> out) {
        for (Places.Volume v : places.volumes()) {
            for (Trash.Item item : Trash.list(v.path)) {
                File file = item.file;
                boolean dir = file.isDirectory();
                out.add(Entry.gathered(new Loc(LocalFs.ID, file.getPath()), file.getName(),
                        PathUtil.parent(item.originalPath), dir, dir ? 0 : file.length(), item.deletedAt, false));
            }
        }
    }

    /** Searches in the background, showing matches as they arrive the first time. */
    private void search(Tab t, int generation, boolean hidden, String focus) {
        Loc base = Virtual.base(t.loc);
        String query = Virtual.query(t.loc);
        Progress progress = new Progress();
        t.search = progress;
        boolean live = t.selection.items().isEmpty();
        if (live) t.note = "Searching…";
        LOADER.execute(() -> {
            List<Entry> all = new ArrayList<>();
            String error = null;
            String note = "";
            long[] shown = new long[1];
            try {
                Fs fs = App.get().places().fs(base.fs);
                if (fs == null) throw new IOException("This network share was removed.");
                Finder.Result r = Finder.run(fs, base, query, hidden, progress, batch -> {
                    all.addAll(batch);
                    long now = SystemClock.uptimeMillis();
                    if (!live || now - shown[0] < 400) return;
                    shown[0] = now;
                    List<Entry> so = new ArrayList<>(all);
                    main.post(() -> {
                        if (generation != t.generation || !t.loading) return;
                        order(t, so);
                        t.selection.setItems(so);
                        t.note = "Searching… " + so.size() + " found";
                        if (tabs.contains(t) && tab() == t) {
                            files.refresh(false);
                            updateStatus();
                        }
                    });
                });
                note = r.found + " found" + (r.truncated ? " (stopped at the first " + Finder.LIMIT + ")" : "")
                        + (r.unreadable > 0 ? ", " + r.unreadable + " folder(s) couldn't be read" : "");
            } catch (Progress.Cancelled e) {
                return;
            } catch (IOException | RuntimeException | LinkageError e) {
                error = e.getMessage() == null ? "Can't search here" : e.getMessage();
            }
            String problem = error;
            String summary = note;
            main.post(() -> {
                if (generation == t.generation) t.note = summary;
                loaded(t, generation, all, problem, focus);
            });
        });
    }

    private void loaded(Tab t, int generation, List<Entry> items, String problem, String focus) {
        if (generation != t.generation) return;
        t.loading = false;
        t.error = problem;
        order(t, items);
        t.all = items;
        t.selection.setItems(items);
        if (focus != null) t.selection.focus(focus);
        if (!tabs.contains(t) || tab() != t) return;
        measure(t);
        files.refresh(focus != null);
        updateStatus();
        host.compare().changed();
        if (pendingRename != null) {
            int i = t.selection.indexOf(pendingRename);
            pendingRename = null;
            if (i >= 0) {
                t.selection.context(i);
                Entry e = t.selection.items().get(i);
                files.post(() -> startRename(e));
            }
        }
    }

    /** Reloads and then starts renaming the named item, for a newly made folder. */
    void reloadAndRename(String name) {
        pendingRename = name;
        load(tab(), name);
    }

    void updateStatus() {
        Tab t = tab();
        long bytes = 0;
        int selected = t.selection.count();
        for (int i = 0; i < t.selection.items().size(); i++) {
            if (t.selection.isSelected(i)) bytes += bytes(t, t.selection.items().get(i));
        }
        Entry at = t.selection.cursorEntry();
        int count = t.selection.items().size();
        String text;
        if (selected > 1 || t.selection.marking()) {
            text = selected + " selected, " + Format.size(bytes) + (t.selection.marking() ? "  (Back clears)" : "");
        } else if (!t.note.isEmpty()) {
            text = t.note;
        } else {
            Usage.Folder inside = at == null ? null : measured(t, at);
            text = count + (count == 1 ? " item" : " items") + (at == null ? "" : "  •  " + at.title()
                    + (inside != null ? "  " + Format.folder(inside) : at.dir ? "" : "  " + Format.size(at.size)));
            if (!t.loading && measuring(t)) text = "Measuring folders…  " + text;
        }
        status.setText(text);
        header.invalidate();
    }

    // ---- Renaming in place

    boolean renaming() { return editor != null; }

    void startRename(Entry entry) {
        endRename(false);
        int index = tab().selection.indexOf(entry.name);
        if (index < 0) return;
        files.reveal(index);
        Context c = getContext();
        EditText field = Ui.field(c, "", entry.title());
        field.setTextSize(12);
        field.setTextColor(Ui.TEXT);
        GradientDrawable box = Ui.round(c, 0xFF0B0D10);
        box.setStroke(Ui.dp(c, 1), Ui.ACCENT);
        field.setBackground(box);
        field.setPadding(Ui.dp(c, 4), Ui.dp(c, 2), Ui.dp(c, 4), Ui.dp(c, 2));
        field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        field.setGravity(tab().grid ? Gravity.CENTER : Gravity.CENTER_VERTICAL);
        editor = field;
        editing = entry;
        editingFolder = tab().loc;
        holder.addView(field, new FrameLayout.LayoutParams(1, 1));
        placeEditor();
        field.setOnEditorActionListener((v, id, event) -> {
            if (event == null || event.getAction() == android.view.KeyEvent.ACTION_DOWN) endRename(true);
            return true;
        });
        // Clicking elsewhere keeps the new name, as on a computer.
        field.setOnFocusChangeListener((v, has) -> {
            if (!has) main.post(() -> {
                if (editor == v) endRename(true);
            });
        });
        field.requestFocus();
        int dot = entry.title().lastIndexOf('.');
        field.setSelection(0, !entry.dir && dot > 0 ? dot : entry.title().length());
        c.getSystemService(InputMethodManager.class).showSoftInput(field, 0);
    }

    /** Keeps the name box over its item; gives up if the item has gone. */
    void placeEditor() {
        if (editor == null) return;
        int index = tab().selection.indexOf(editing.name);
        if (index < 0) {
            endRename(false);
            return;
        }
        android.graphics.Rect r = files.nameRect(index);
        FrameLayout.LayoutParams p = (FrameLayout.LayoutParams) editor.getLayoutParams();
        p.width = Math.max(Ui.dp(getContext(), 60), r.width());
        p.height = r.height();
        p.leftMargin = r.left;
        p.topMargin = r.top;
        editor.setLayoutParams(p);
    }

    void endRename(boolean commit) {
        EditText field = editor;
        if (field == null) return;
        editor = null;
        String name = field.getText().toString().trim();
        getContext().getSystemService(InputMethodManager.class)
                .hideSoftInputFromWindow(field.getWindowToken(), 0);
        if (field.isFocused()) files.requestFocus();
        holder.removeView(field);
        if (commit) host.actions().renameTo(this, editingFolder, editing, name);
    }

    // ---- Focus

    void focusToolbar() { (lastToolbar != null ? lastToolbar : up).requestFocus(); }

    void setActive(boolean active) {
        isActive = active;
        setBackgroundColor(active ? 0xFF3C6BC0 : Ui.BG);
    }

    boolean isActive() { return isActive; }
}
