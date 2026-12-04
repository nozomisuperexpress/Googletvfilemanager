package app.tvfiles.ui;

import android.app.Dialog;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import app.tvfiles.App;
import app.tvfiles.Places;
import app.tvfiles.R;
import app.tvfiles.core.Entry;
import app.tvfiles.core.Format;
import app.tvfiles.core.Fs;
import app.tvfiles.core.Loc;
import app.tvfiles.core.LocalFs;
import app.tvfiles.core.PathUtil;
import app.tvfiles.core.Sizes;
import app.tvfiles.core.Usage;
import app.tvfiles.core.Virtual;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * What is using the room on a drive or in a folder: a ring and a list, largest first. OK on a
 * folder goes into it; holding OK on an item offers to show it among the files or to bin it.
 */
final class StorageScreen {
    private static final ExecutorService LISTING = Executors.newSingleThreadExecutor();
    private static final int[] COLORS = {0xFF4C8DFF, 0xFF63D68A, 0xFFF2C55C, 0xFFE07BD0, 0xFF4FD0D6,
            0xFFF08A4B, 0xFFA48BFF, 0xFFC7D85A, 0xFFEF6F7A, 0xFF8FB8E8};
    private static final int OTHER = 0xFF7A8294, TRASH = 0xFFE5483C, SYSTEM = 0xFF4A5162, FREE = 0xFF272C37;
    private static final int MOST_ROWS = 150;

    private final MainActivity host;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Dialog dialog;
    private final RingView ring;
    private final LinearLayout list;
    private final ScrollView scroll;
    private final TextView title, status, mode, up;
    private final List<Loc> history = new ArrayList<>();
    private Loc folder;
    private boolean byType;
    /** The result now on screen, and a count that drops answers arriving too late. */
    private Usage.Folder shown;
    private boolean listing;
    private int generation;
    private List<Usage.Part> parts = new ArrayList<>();
    /** The name of the row to focus after a rebuild. */
    private String focus;

    private final Runnable poll = new Runnable() {
        @Override public void run() {
            update();
            main.postDelayed(this, 300);
        }
    };

    static void open(MainActivity host, Loc folder) {
        new StorageScreen(host, folder).show();
    }

    private StorageScreen(MainActivity host, Loc start) {
        this.host = host;
        folder = start;
        dialog = new Dialog(host, android.R.style.Theme_Material_NoActionBar_Fullscreen);

        LinearLayout body = new LinearLayout(host);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setBackgroundColor(Ui.BG);
        int pad = dp(14);
        body.setPadding(pad, pad, pad, pad);

        LinearLayout bar = new LinearLayout(host);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        title = Ui.text(host, "", 17, Ui.TEXT);
        title.setEllipsize(TextUtils.TruncateAt.START);
        bar.addView(title, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        // The other drives, one button each.
        List<Places.Volume> volumes = App.get().places().volumes();
        if (volumes.size() > 1) {
            for (Places.Volume v : volumes) {
                bar.addView(Ui.button(host, v.name, () -> go(new Loc(LocalFs.ID, v.path))), Ui.spaced(host, -2));
            }
        }
        up = Ui.button(host, "Up", this::up);
        bar.addView(up, Ui.spaced(host, -2));
        mode = Ui.button(host, "By type", () -> {
            byType = !byType;
            rebuild();
        });
        bar.addView(mode, Ui.spaced(host, -2));
        bar.addView(Ui.button(host, "Show in files", () -> showFolder(folder, null)), Ui.spaced(host, -2));
        bar.addView(Ui.button(host, "Close", dialog::dismiss));
        body.addView(bar);

        LinearLayout middle = new LinearLayout(host);
        ring = new RingView(host);
        middle.addView(ring, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 2));
        scroll = new ScrollView(host);
        list = new LinearLayout(host);
        list.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(list);
        middle.addView(scroll, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 3));
        body.addView(middle, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));

        status = Ui.text(host, "", 12, Ui.DIM);
        body.addView(status);

        ring.onSlice(row -> {
            View v = list.getChildAt(row);
            if (v != null) v.performClick();
        });
        dialog.setContentView(body);
        dialog.setOnKeyListener((d, key, event) -> {
            if (key != KeyEvent.KEYCODE_BACK && key != KeyEvent.KEYCODE_ESCAPE) return false;
            if (event.getAction() == KeyEvent.ACTION_UP) back();
            return true;
        });
        dialog.setOnDismissListener(d -> main.removeCallbacks(poll));
    }

    private int dp(float v) { return Ui.dp(host, v); }

    private void show() {
        dialog.show();
        go(folder);
        history.clear();
        poll.run();
    }

    private void go(Loc to) {
        if (!to.equals(folder)) history.add(folder);
        load(to, null);
    }

    private void load(Loc to, String focusName) {
        folder = to;
        focus = focusName;
        generation++;
        listing = false;
        shown = null;
        parts = new ArrayList<>();
        title.setText(App.get().places().describe(to));
        up.setVisibility(App.get().places().isRoot(to) ? View.GONE : View.VISIBLE);
        list.removeAllViews();
        ring.set(new ArrayList<>(), "…", "Measuring");
        update();
    }

    private void up() {
        if (App.get().places().isRoot(folder)) return;
        String from = PathUtil.name(folder.path);
        history.add(folder);
        load(folder.parent(), from);
    }

    private void back() {
        if (history.isEmpty()) {
            dialog.dismiss();
            return;
        }
        String from = PathUtil.name(folder.path);
        load(history.remove(history.size() - 1), from);
    }

    /** Asks for the folder to be measured and shows each new result. */
    private void update() {
        if (host.isDestroyed()) return;
        Sizes sizes = App.get().sizes();
        boolean fresh = sizes.fresh(folder);
        if (!fresh) sizes.want(Collections.singletonList(folder));
        Usage.Folder now = sizes.get(folder);
        status.setText(!fresh
                ? "Measuring… " + Format.items(sizes.looked()) + " looked at"
                : now != null && now.unreadable > 0
                        ? "Some protected folders can't be read. OK opens a folder; hold OK for more."
                        : "OK opens a folder; hold OK for more.");
        // Parts of a larger result are new objects each time, so compare what they hold.
        if (now == null || listing || same(now, shown)) return;
        listing = true;
        int mine = generation;
        Loc at = folder;
        LISTING.execute(() -> {
            List<Entry> entries = null;
            long total = -1, free = -1;
            try {
                Fs fs = App.get().places().fs(at.fs);
                if (fs != null) entries = fs.list(at.path);
                if (LocalFs.ID.equals(at.fs) && App.get().places().isRoot(at)) {
                    File drive = new File(at.path);
                    total = drive.getTotalSpace();
                    free = drive.getUsableSpace();
                }
            } catch (IOException | RuntimeException | LinkageError ignored) {
                // Reported below.
            }
            List<Entry> found = entries;
            long size = total, room = free;
            main.post(() -> {
                if (mine != generation) return;
                listing = false;
                shown = now;
                if (found == null) {
                    ring.set(new ArrayList<>(), "?", "Can't read this folder");
                    return;
                }
                parts = Usage.parts(now, found, size, room);
                rebuild();
            });
        });
    }

    private static boolean same(Usage.Folder a, Usage.Folder b) {
        return b != null && a.bytes == b.bytes && a.files == b.files && a.folders == b.folders;
    }

    private void rebuild() {
        mode.setText(byType ? "By folder" : "By type");
        if (shown == null) return;
        List<Usage.Part> rows = byType ? types() : parts;
        long sum = 0;
        for (Usage.Part p : rows) sum += p.bytes;

        View had = list.getFocusedChild();
        if (had != null && had.getTag() instanceof String) focus = (String) had.getTag();
        list.removeAllViews();
        List<RingView.Slice> slices = new ArrayList<>();
        View wanted = null;
        int items = 0;
        long rest = 0;
        for (Usage.Part p : rows) {
            boolean ordinary = !special(p.kind);
            if (ordinary && items >= MOST_ROWS) {
                rest += p.bytes;
                continue;
            }
            int color = color(p.kind, ordinary ? items : 0);
            if (ordinary) items++;
            int index = list.getChildCount();
            View row = row(p, color, sum, index);
            if (p.name.equals(focus)) wanted = row;
            // The smaller things share one grey slice, though each keeps its row.
            if (ordinary && items > COLORS.length) rest += p.bytes;
            else if (p.bytes > 0) slices.add(new RingView.Slice(p.bytes, color, index, p.name));
        }
        if (rest > 0) {
            int at = 0;
            while (at < slices.size() && slices.get(at).color != TRASH && slices.get(at).color != SYSTEM
                    && slices.get(at).color != FREE) at++;
            slices.add(at, new RingView.Slice(rest, OTHER, -1, "Smaller items"));
        }
        ring.set(slices, Format.size(shown.bytes), Format.items(shown.items()));
        if (list.getChildCount() == 0) {
            list.addView(Ui.text(host, "This folder is empty", 13, Ui.DIM));
        } else if (wanted != null) {
            wanted.requestFocus();
        } else {
            list.getChildAt(0).requestFocus();
        }
        focus = null;
    }

    private List<Usage.Part> types() {
        List<Usage.Part> out = new ArrayList<>();
        for (int i = 0; i < Usage.TYPES.length; i++) {
            if (shown.types[i] > 0) out.add(new Usage.Part(Usage.TYPES[i], "type", shown.types[i], 0));
        }
        out.sort((a, b) -> Long.compare(b.bytes, a.bytes));
        // The rest of a whole drive belongs here too.
        for (Usage.Part p : parts) {
            if (p.kind.equals(Usage.Part.SYSTEM) || p.kind.equals(Usage.Part.FREE)) out.add(p);
        }
        return out;
    }

    private static boolean special(String kind) {
        return kind.equals(Usage.Part.TRASH) || kind.equals(Usage.Part.SYSTEM) || kind.equals(Usage.Part.FREE);
    }

    private static int color(String kind, int index) {
        switch (kind) {
            case Usage.Part.TRASH: return TRASH;
            case Usage.Part.SYSTEM: return SYSTEM;
            case Usage.Part.FREE: return FREE;
            default: return index < COLORS.length ? COLORS[index] : OTHER;
        }
    }

    private View row(Usage.Part p, int color, long sum, int index) {
        LinearLayout row = new LinearLayout(host);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(8), dp(6), dp(8), dp(6));
        row.setBackground(Ui.states(host, 0));
        row.setTag(p.name);

        View dot = new View(host);
        GradientDrawable round = Ui.round(host, color);
        // Free space is nearly the background's colour, so it gets an edge.
        if (color == FREE) round.setStroke(dp(1), Ui.DIM);
        dot.setBackground(round);
        row.addView(dot, new LinearLayout.LayoutParams(dp(12), dp(12)));

        LinearLayout words = new LinearLayout(host);
        words.setOrientation(LinearLayout.VERTICAL);
        words.setPadding(dp(10), 0, dp(8), 0);
        TextView name = Ui.text(host, p.name, 13, Ui.TEXT);
        name.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        words.addView(name);
        String under = p.kind.equals(Usage.Part.FOLDER) || p.kind.equals(Usage.Part.TRASH)
                ? "Folder · " + Format.items(p.items) : "";
        if (!under.isEmpty()) words.addView(Ui.text(host, under, 10, Ui.DIM));
        row.addView(words, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));

        TextView size = Ui.text(host, Format.size(p.bytes), 13, Ui.TEXT);
        size.setGravity(Gravity.END);
        row.addView(size, new LinearLayout.LayoutParams(dp(72), LinearLayout.LayoutParams.WRAP_CONTENT));
        double share = sum <= 0 ? 0 : 100.0 * p.bytes / sum;
        TextView percent = Ui.text(host, share > 0 && share < 0.1 ? "<0.1%"
                : String.format(Locale.US, "%.1f%%", share), 11, Ui.DIM);
        percent.setGravity(Gravity.END);
        row.addView(percent, new LinearLayout.LayoutParams(dp(52), LinearLayout.LayoutParams.WRAP_CONTENT));

        boolean item = p.kind.equals(Usage.Part.FILE) || p.kind.equals(Usage.Part.FOLDER);
        Ui.holdable(row, () -> activate(p), item ? () -> menu(p) : null, null);
        row.setOnFocusChangeListener((v, has) -> {
            if (has) ring.light(index);
        });
        row.setOnHoverListener((v, event) -> {
            ring.light(index);
            return false;
        });
        list.addView(row, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        return row;
    }

    private void activate(Usage.Part p) {
        switch (p.kind) {
            case Usage.Part.FOLDER:
                go(folder.child(p.name));
                break;
            case Usage.Part.FILE:
                menu(p);
                break;
            case Usage.Part.TRASH:
                showFolder(Virtual.trash(), null);
                break;
            case Usage.Part.SYSTEM:
                Ui.message(host, p.name, "Installed apps, their data and Android itself. A file manager "
                        + "can't look inside these. Remove or clear apps in the TV's own Settings.");
                break;
            default:
                break;
        }
    }

    private void menu(Usage.Part p) {
        Loc item = folder.child(p.name);
        MenuList m = new MenuList();
        if (p.kind.equals(Usage.Part.FOLDER)) m.add("Look inside", () -> go(item));
        m.add(R.drawable.ic_folder, "Show in files", () -> showFolder(folder, p.name));
        m.add(R.drawable.ic_trash, "Move to trash", () -> host.actions().trash(Collections.singletonList(item)))
                .enabled(!Virtual.insideTrash(item));
        m.showLarge(host, p.name + "  (" + Format.size(p.bytes) + ")");
    }

    /** Closes this and opens a folder in the active pane, with the cursor on an item. */
    private void showFolder(Loc at, String item) {
        dialog.dismiss();
        PaneView pane = host.activePane();
        pane.navigate(at, item);
        pane.files.requestFocus();
    }
}
