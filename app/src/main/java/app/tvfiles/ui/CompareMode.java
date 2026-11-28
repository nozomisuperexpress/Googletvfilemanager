package app.tvfiles.ui;

import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import app.tvfiles.App;
import app.tvfiles.R;
import app.tvfiles.core.Compare;
import app.tvfiles.core.Entry;
import app.tvfiles.core.Fs;
import app.tvfiles.core.Loc;
import app.tvfiles.core.PathUtil;
import app.tvfiles.core.Progress;
import app.tvfiles.core.Virtual;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Compare mode: the two ordinary panes marked against each other, with a bar above them. Every
 * file action works as usual; this only marks, selects and filters.
 */
final class CompareMode {
    /** The most items looked through inside one pair of folders. */
    private static final int FOLDER_LIMIT = 20000;

    private final MainActivity host;
    private final PaneView[] panes;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService walker = Executors.newCachedThreadPool();

    final LinearLayout bar;
    private final TextView summary;
    private final TextView selectLeft, selectRight, onlyButton, togetherButton;

    private boolean on;
    private boolean differencesOnly;
    private boolean together = true;

    /** The marks of each side by item name, and the folder they were made for. */
    private final List<Map<String, Compare.State>> marks = new ArrayList<>();
    private final Loc[] markedFor = new Loc[2];
    /** Results of folder walks, shown again while they are repeated after a change. */
    private final Map<String, Compare.State> known = new HashMap<>();
    private Progress walking;

    CompareMode(MainActivity host, PaneView[] panes) {
        this.host = host;
        this.panes = panes;
        for (int i = 0; i < 2; i++) marks.add(new HashMap<>());
        bar = new LinearLayout(host);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(0xFF1F2E4A);
        bar.setPadding(Ui.dp(host, 8), Ui.dp(host, 3), Ui.dp(host, 4), Ui.dp(host, 3));
        bar.setVisibility(View.GONE);
        summary = Ui.text(host, "", 11, Ui.TEXT);
        summary.setSingleLine(false);
        summary.setMaxLines(2);
        summary.setEllipsize(TextUtils.TruncateAt.END);
        bar.addView(summary, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        selectLeft = button("◀ Select new", () -> select(0));
        selectRight = button("Select new ▶", () -> select(1));
        onlyButton = button("Differences only", () -> {
            differencesOnly = !differencesOnly;
            show();
        });
        togetherButton = button("Open together", () -> {
            together = !together;
            show();
        });
        android.widget.ImageView close = Ui.icon(host, R.drawable.ic_close, "Stop comparing", this::toggle);
        bar.addView(close, new LinearLayout.LayoutParams(Ui.dp(host, 26), Ui.dp(host, 24)));
    }

    private TextView button(String label, Runnable action) {
        TextView t = Ui.button(host, label, action);
        t.setTextSize(11);
        t.setPadding(Ui.dp(host, 7), Ui.dp(host, 3), Ui.dp(host, 7), Ui.dp(host, 3));
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[] {android.R.attr.state_focused}, Ui.round(host, Ui.FOCUS));
        GradientDrawable lit = Ui.round(host, 0xFF354A6E);
        lit.setStroke(Math.max(1, Ui.dp(host, 1)), Ui.ACCENT);
        s.addState(new int[] {android.R.attr.state_activated}, lit);
        s.addState(new int[] {android.R.attr.state_hovered}, Ui.round(host, Ui.HOVER));
        s.addState(new int[] {}, Ui.round(host, Ui.CHIP));
        t.setBackground(s);
        bar.addView(t, Ui.spaced(host, LinearLayout.LayoutParams.WRAP_CONTENT));
        return t;
    }

    boolean on() { return on; }

    void toggle() {
        // Comparing needs two folders side by side.
        if (!on) host.beforeCompare();
        on = !on;
        differencesOnly = false;
        known.clear();
        if (!on) {
            stopWalking();
            for (int i = 0; i < 2; i++) {
                marks.get(i).clear();
                markedFor[i] = null;
            }
            if (bar.hasFocus()) host.focusFiles();
            bar.setVisibility(View.GONE);
            for (PaneView p : panes) p.applyFilter();
        } else {
            bar.setVisibility(View.VISIBLE);
            changed();
        }
        host.redraw();
        host.compareToggled();
        if (!on) host.afterCompare();
    }

    private void stopWalking() {
        if (walking != null) walking.cancel();
        walking = null;
    }

    /** The mark of an item, or null when there is none to show. */
    Compare.State state(PaneView pane, Entry e) {
        if (!on) return null;
        int side = pane == panes[0] ? 0 : 1;
        if (!pane.tab().loc.equals(markedFor[side])) return null;
        return marks.get(side).get(e.name);
    }

    /** What a pane should list: everything, or only what differs. */
    List<Entry> filter(PaneView pane, List<Entry> all) {
        if (!on || !differencesOnly) return all;
        List<Entry> out = new ArrayList<>();
        for (Entry e : all) if (state(pane, e) != Compare.State.SAME) out.add(e);
        return out;
    }

    /** Marks both panes afresh. Called whenever either shows a new or changed folder. */
    void changed() {
        if (!on) return;
        stopWalking();
        markedFor[0] = markedFor[1] = null;
        marks.get(0).clear();
        marks.get(1).clear();
        String problem = problem();
        if (problem != null) {
            show(problem);
            return;
        }
        Tab a = panes[0].tab();
        Tab b = panes[1].tab();
        Fs fsA = panes[0].fs();
        Fs fsB = panes[1].fs();
        markedFor[0] = a.loc;
        markedFor[1] = b.loc;
        Map<String, Entry> pairs = Compare.match(a.all, b.all);
        Map<String, Entry> back = Compare.match(b.all, a.all);
        for (Entry e : b.all) marks.get(1).put(e.name, Compare.state(e, back.get(e.name)));
        List<Entry[]> folders = new ArrayList<>();
        for (Entry e : a.all) {
            Entry other = pairs.get(e.name);
            Compare.State s = Compare.state(e, other);
            if (s == Compare.State.CHECKING) {
                folders.add(new Entry[] {e, other});
                Compare.State before = known.get(pair(a.loc.child(e.name), b.loc.child(other.name)));
                if (before != null) s = before;
                marks.get(1).put(other.name, s);
            }
            marks.get(0).put(e.name, s);
        }
        show();
        if (folders.isEmpty()) return;
        Progress progress = new Progress();
        walking = progress;
        boolean hidden = App.get().settings().showHidden();
        Loc locA = a.loc, locB = b.loc;
        walker.execute(() -> {
            for (Entry[] f : folders) {
                Loc x = locA.child(f[0].name), y = locB.child(f[1].name);
                Compare.State result;
                try {
                    result = f[0].link || f[1].link ? Compare.State.UNKNOWN
                            : Compare.folders(fsA, x.path, fsB, y.path, hidden, FOLDER_LIMIT, progress);
                } catch (Progress.Cancelled e) {
                    return;
                }
                main.post(() -> {
                    if (progress.isCancelled()) return;
                    known.put(pair(x, y), result);
                    marks.get(0).put(f[0].name, result);
                    marks.get(1).put(f[1].name, result);
                    show();
                });
            }
        });
    }

    private static String pair(Loc a, Loc b) { return a + "\n" + b; }

    /** Why the panes can't be compared just now, or null. */
    private String problem() {
        for (PaneView p : panes) {
            Tab t = p.tab();
            if (Virtual.isVirtual(t.loc) || Virtual.insideTrash(t.loc)) {
                return "Compare works on two ordinary folders. Open a folder in each pane.";
            }
            if (t.loading) return "Comparing…";
            if (t.error != null || p.fs() == null) return "One of the folders can't be opened.";
        }
        if (panes[0].tab().loc.equals(panes[1].tab().loc)) {
            return "Both panes show the same folder. Open a different folder in one of them.";
        }
        return null;
    }

    private void show(String text) {
        summary.setText(text);
        refresh(false);
    }

    /** Updates the bar and both panes from the marks. */
    private void show() {
        String problem = problem();
        if (problem != null) {
            show(problem);
            return;
        }
        int[] only = new int[2];
        int[] newer = new int[2];
        int different = 0, folders = 0, same = 0, checking = 0, unknown = 0;
        for (int side = 0; side < 2; side++) {
            for (Compare.State s : marks.get(side).values()) {
                if (s == Compare.State.ONLY_HERE) only[side]++;
                if (s == Compare.State.NEWER) newer[side]++;
                if (side == 1) continue;
                if (s == Compare.State.DIFFERENT) different++;
                if (s == Compare.State.FOLDER_DIFFERS) folders++;
                if (s == Compare.State.SAME) same++;
                if (s == Compare.State.CHECKING) checking++;
                if (s == Compare.State.UNKNOWN) unknown++;
            }
        }
        StringBuilder b = new StringBuilder();
        b.append("Left: ").append(only[0]).append(" only there, ").append(newer[0]).append(" newer")
                .append("   Right: ").append(only[1]).append(" only there, ").append(newer[1]).append(" newer\n");
        b.append(same).append(" the same");
        if (different > 0) b.append(", ").append(different).append(" differ in size");
        if (folders > 0) b.append(", ").append(folders).append(folders == 1 ? " folder differs" : " folders differ")
                .append(" inside");
        if (checking > 0) b.append(", checking ").append(checking).append(" folder(s)…");
        if (unknown > 0) b.append(", ").append(unknown).append(" folder(s) not checked");
        summary.setText(b);
        refresh(true);
    }

    private void refresh(boolean usable) {
        onlyButton.setActivated(differencesOnly);
        togetherButton.setActivated(together);
        onlyButton.setText(differencesOnly ? "✓ Differences only" : "Differences only");
        togetherButton.setText(together ? "✓ Open together" : "Open together");
        selectLeft.setAlpha(usable ? 1f : 0.4f);
        selectRight.setAlpha(usable ? 1f : 0.4f);
        for (PaneView p : panes) p.applyFilter();
        host.redraw();
    }

    /** Selects what one side has that the other lacks or has an older copy of. */
    private void select(int side) {
        PaneView pane = panes[side];
        List<String> names = new ArrayList<>();
        for (Entry e : pane.tab().selection.items()) {
            Compare.State s = state(pane, e);
            if (s != null && s.worthCopying()) names.add(e.name);
        }
        pane.tab().selection.select(names);
        pane.files.requestFocus();
        pane.updateStatus();
        pane.files.invalidate();
        String where = side == 0 ? "left" : "right";
        Ui.toast(host, names.isEmpty() ? "Nothing on the " + where + " is missing or newer on the other side"
                : names.size() + " selected on the " + where + ". Drag them across, or use Copy to other pane.");
    }

    // ---- Moving about

    /** Before a pane opens a folder: the other follows into its folder of the same name. */
    void opening(PaneView pane, Entry folder) {
        if (!on || !together) return;
        PaneView other = host.other(pane);
        if (state(pane, folder) == null) return;
        Entry match = Compare.match(java.util.Collections.singletonList(folder), other.tab().all)
                .get(folder.name);
        if (match != null && match.dir) other.navigate(match.at(other.tab().loc), null);
    }

    /** Before a pane goes up: the other goes too if both are in folders of the same name. */
    void goingUp(PaneView pane) {
        if (!on || !together) return;
        PaneView other = host.other(pane);
        Loc a = pane.tab().loc, b = other.tab().loc;
        if (Virtual.isVirtual(a) || Virtual.isVirtual(b) || !other.canGoUp()) return;
        if (PathUtil.name(a.path).equalsIgnoreCase(PathUtil.name(b.path))) other.upAlone();
    }
}
