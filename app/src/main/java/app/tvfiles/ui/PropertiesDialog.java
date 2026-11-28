package app.tvfiles.ui;

import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import app.tvfiles.App;
import app.tvfiles.Places;
import app.tvfiles.R;
import app.tvfiles.Settings;
import app.tvfiles.core.Checksums;
import app.tvfiles.core.Entry;
import app.tvfiles.core.Format;
import app.tvfiles.core.Fs;
import app.tvfiles.core.Loc;
import app.tvfiles.core.LocalFs;
import app.tvfiles.core.PathUtil;
import app.tvfiles.core.Progress;
import app.tvfiles.core.Tree;
import app.tvfiles.core.Virtual;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The properties box, laid out like a desktop file manager's: a title bar, tabs, the icon and
 * name, then labelled values in groups, and OK at the bottom.
 */
final class PropertiesDialog {
    private static final ExecutorService WORK = Executors.newCachedThreadPool();
    private static final int FACE = 0xFF1D212A;
    private static final int EDGE = 0xFF465063;
    private static final int LINE = 0xFF333B4A;

    private final MainActivity host;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Dialog dialog;
    private final Progress counting = new Progress();
    private final Progress hashing = new Progress();

    private final Loc folder;
    /** The items described; for a folder's own properties, a stand-in for the folder. */
    private final List<Entry> entries = new ArrayList<>();
    private final List<Loc> items = new ArrayList<>();
    private final boolean itself;

    private LinearLayout general;
    private LinearLayout checksums;
    private TextView generalTab, checksumTab;
    private boolean hashStarted;

    /** Shows the details of the given items, or of the folder itself when there are none. */
    static void show(MainActivity host, Loc folder, List<Entry> targets) {
        if (targets.isEmpty() && Virtual.isVirtual(folder)) return;
        new PropertiesDialog(host, folder, targets).open();
    }

    private PropertiesDialog(MainActivity host, Loc folder, List<Entry> targets) {
        this.host = host;
        this.folder = folder;
        dialog = new Dialog(host);
        itself = targets.isEmpty();
        if (itself) {
            entries.add(new Entry(App.get().places().title(folder), true, 0, 0));
            items.add(folder);
        } else {
            for (Entry e : targets) {
                entries.add(e);
                items.add(e.at(folder));
            }
        }
    }

    private int dp(float v) { return Ui.dp(host, v); }

    private static Places places() { return App.get().places(); }

    private boolean single() { return items.size() == 1; }

    /** A whole drive or the top of a network share, which is described by its space. */
    private boolean drive() { return single() && entries.get(0).dir && places().isRoot(items.get(0)); }

    private String name() {
        if (single()) return itself ? places().title(items.get(0)) : entries.get(0).title();
        return items.size() + " items";
    }

    // ---- The window

    private void open() {
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout box = new LinearLayout(host);
        box.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable frame = Ui.round(host, FACE);
        frame.setStroke(dp(1), EDGE);
        box.setBackground(frame);
        box.setPadding(dp(1), dp(1), dp(1), dp(1));

        LinearLayout title = new LinearLayout(host);
        title.setGravity(Gravity.CENTER_VERTICAL);
        GradientDrawable strip = new GradientDrawable();
        strip.setColor(Ui.BAR);
        float r = dp(5);
        strip.setCornerRadii(new float[] {r, r, r, r, 0, 0, 0, 0});
        title.setBackground(strip);
        title.setPadding(dp(10), dp(3), dp(4), dp(3));
        title.addView(new IconView(host, entries, folder), new LinearLayout.LayoutParams(dp(16), dp(16)));
        TextView words = Ui.text(host, name() + " Properties", 13, Ui.TEXT);
        words.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        words.setPadding(dp(8), 0, dp(8), 0);
        title.addView(words, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        title.addView(Ui.icon(host, R.drawable.ic_close, "Close", dialog::dismiss),
                new LinearLayout.LayoutParams(dp(28), dp(26)));
        box.addView(title);

        LinearLayout tabs = new LinearLayout(host);
        tabs.setPadding(dp(10), dp(6), dp(10), 0);
        generalTab = tab("General", () -> select(false));
        tabs.addView(generalTab);
        boolean file = single() && !entries.get(0).dir;
        if (file) {
            checksumTab = tab("Checksums", () -> select(true));
            tabs.addView(checksumTab);
        }
        box.addView(tabs);

        general = page();
        checksums = page();
        // Both pages are always laid out, so the box keeps its size when switching.
        FrameLayout pages = new FrameLayout(host);
        pages.addView(general);
        pages.addView(checksums);
        GradientDrawable sheet = new GradientDrawable();
        sheet.setColor(Ui.PANEL);
        sheet.setStroke(dp(1), LINE);
        pages.setBackground(sheet);
        ScrollView scroll = new ScrollView(host);
        scroll.setFocusable(false);
        scroll.addView(pages);
        LinearLayout.LayoutParams body = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT, 1);
        body.setMargins(dp(10), 0, dp(10), 0);
        box.addView(scroll, body);

        LinearLayout buttons = new LinearLayout(host);
        buttons.setGravity(Gravity.END);
        buttons.setPadding(dp(10), dp(8), dp(10), dp(8));
        TextView ok = Ui.button(host, "OK", dialog::dismiss);
        ok.setMinWidth(dp(86));
        buttons.addView(ok);
        box.addView(buttons);

        fillGeneral();
        select(false);

        dialog.setContentView(box);
        dialog.setOnDismissListener(d -> {
            counting.cancel();
            hashing.cancel();
        });
        Window window = dialog.getWindow();
        window.setBackgroundDrawable(new ColorDrawable(0));
        dialog.show();
        window.setLayout(Math.min(dp(480), host.getResources().getDisplayMetrics().widthPixels - dp(16)),
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
        ok.requestFocus();
    }

    private LinearLayout page() {
        LinearLayout page = new LinearLayout(host);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(14), dp(10), dp(14), dp(12));
        return page;
    }

    private TextView tab(String label, Runnable action) {
        TextView t = Ui.button(host, label, action);
        t.setTextSize(12);
        t.setPadding(dp(14), dp(4), dp(14), dp(4));
        t.setBackground(tabBackground());
        return t;
    }

    private Drawable tabBackground() {
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[] {android.R.attr.state_focused}, corners(Ui.FOCUS));
        s.addState(new int[] {android.R.attr.state_activated}, corners(Ui.PANEL));
        s.addState(new int[] {android.R.attr.state_hovered}, corners(Ui.HOVER));
        s.addState(new int[] {}, corners(0xFF242A35));
        return s;
    }

    private Drawable corners(int color) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        float r = dp(5);
        d.setCornerRadii(new float[] {r, r, r, r, 0, 0, 0, 0});
        d.setStroke(dp(1), LINE);
        return d;
    }

    private void select(boolean hashes) {
        general.setVisibility(hashes ? View.INVISIBLE : View.VISIBLE);
        checksums.setVisibility(hashes ? View.VISIBLE : View.INVISIBLE);
        generalTab.setActivated(!hashes);
        if (checksumTab != null) checksumTab.setActivated(hashes);
        if (hashes && !hashStarted) {
            hashStarted = true;
            fillChecksums();
        }
    }

    // ---- General

    private void header(LinearLayout page) {
        LinearLayout header = new LinearLayout(host);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.addView(new IconView(host, entries, folder), new LinearLayout.LayoutParams(dp(48), dp(48)));
        TextView name = Ui.text(host, name(), 13, Ui.TEXT);
        name.setSingleLine(false);
        name.setMaxLines(2);
        name.setEllipsize(TextUtils.TruncateAt.END);
        GradientDrawable field = Ui.round(host, 0xFF0D0F13);
        field.setStroke(dp(1), LINE);
        name.setBackground(field);
        name.setPadding(dp(8), dp(5), dp(8), dp(5));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1);
        p.setMarginStart(dp(48));
        header.addView(name, p);
        page.addView(header);
    }

    private void line(LinearLayout page) {
        View line = new View(host);
        line.setBackgroundColor(LINE);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Math.max(1, dp(1)));
        p.setMargins(0, dp(8), 0, dp(6));
        page.addView(line, p);
    }

    /** A label and its value, in the two columns all rows share. */
    private TextView row(LinearLayout page, String label, String value) {
        LinearLayout row = new LinearLayout(host);
        row.setPadding(0, dp(2), 0, dp(2));
        row.addView(Ui.text(host, label, 12, Ui.DIM), new LinearLayout.LayoutParams(dp(96),
                LinearLayout.LayoutParams.WRAP_CONTENT));
        TextView text = Ui.text(host, value, 12, Ui.TEXT);
        text.setSingleLine(false);
        text.setMaxLines(3);
        text.setEllipsize(TextUtils.TruncateAt.END);
        row.addView(text, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        page.addView(row);
        return text;
    }

    /** The path as it would be typed: a file path, or a Windows network path. */
    private String path(Loc loc) {
        if (LocalFs.ID.equals(loc.fs)) return loc.path;
        for (Settings.Share s : App.get().settings().shares()) {
            if (s.id.equals(loc.fs)) {
                String rest = loc.path.equals("/") ? "" : loc.path.replace('/', '\\');
                return "\\\\" + s.host + "\\" + s.share + rest;
            }
        }
        return loc.path;
    }

    private void fillGeneral() {
        header(general);
        line(general);
        if (drive()) {
            fillDrive();
            return;
        }
        Entry one = single() ? entries.get(0) : null;
        boolean trashed = Virtual.isTrash(folder);
        TextView modified = null;
        TextView attributes = null;
        TextView dimensions = null;
        if (one != null) {
            row(general, one.dir ? "Type:" : "Type of file:", Format.kind(one));
            if (!one.dir && Format.isImage(one.title())) dimensions = row(general, "Dimensions:", "…");
        } else {
            String kind = Format.kind(entries.get(0));
            for (Entry e : entries) if (!Format.kind(e).equals(kind)) kind = null;
            row(general, "Type:", kind == null ? "Multiple types" : "All of type " + kind);
        }
        line(general);
        if (trashed && one != null) {
            row(general, "Was in:", one.note);
        } else if (one != null) {
            row(general, "Location:", places().describe(items.get(0).parent()));
            row(general, "Full path:", path(items.get(0)));
        } else {
            Loc parent = items.get(0).parent();
            for (Loc item : items) if (!item.parent().equals(parent)) parent = null;
            row(general, "Location:", parent == null || trashed ? "Various folders"
                    : "All in " + places().describe(parent));
        }
        TextView size = row(general, "Size:", "Calculating…");
        TextView contains = one == null || one.dir ? row(general, "Contains:", "Calculating…") : null;
        if (one != null) {
            line(general);
            if (trashed) {
                row(general, "Deleted:", Format.longDate(one.modified));
            } else {
                modified = row(general, "Modified:", "…");
                attributes = row(general, "Attributes:", "…");
            }
        }
        load(size, contains, modified, attributes, dimensions);
    }

    /** Adds up sizes in the background, showing the running totals. */
    private void load(TextView size, TextView contains, TextView modified, TextView attributes,
            TextView dimensions) {
        long[] totals = new long[3];
        boolean[] done = new boolean[1];
        Runnable running = new Runnable() {
            @Override public void run() {
                if (done[0] || counting.isCancelled()) return;
                if (totals[0] + totals[1] > 0) {
                    size.setText(Format.exactSize(totals[2]) + "…");
                    if (contains != null) contains.setText(contents(totals) + "…");
                }
                main.postDelayed(this, 300);
            }
        };
        main.postDelayed(running, 300);
        List<Loc> all = new ArrayList<>(items);
        WORK.execute(() -> {
            String problem = null;
            try {
                for (Loc item : all) {
                    Fs fs = places().fs(item.fs);
                    if (fs == null) throw new IOException("That network share is no longer saved");
                    Entry e = fs.stat(item.path);
                    if (e == null) throw new IOException("It no longer exists");
                    if (all.size() == 1) details(fs, item, e, modified, attributes, dimensions);
                    // A folder described on its own isn't counted among its contents.
                    if (all.size() == 1 && e.dir) {
                        if (!e.link) {
                            for (Entry child : fs.list(item.path)) {
                                Tree.count(fs, PathUtil.join(item.path, child.name), child, counting, totals);
                            }
                        }
                    } else {
                        Tree.count(fs, item.path, e, counting, totals);
                    }
                }
            } catch (Progress.Cancelled e) {
                return;
            } catch (IOException | RuntimeException | LinkageError e) {
                problem = "Unavailable. " + e.getMessage();
            }
            String failed = problem;
            main.post(() -> {
                done[0] = true;
                size.setText(failed != null ? failed : Format.exactSize(totals[2]));
                if (contains != null) contains.setText(failed != null ? "Unavailable" : contents(totals));
            });
        });
    }

    private static String contents(long[] totals) {
        return String.format(java.util.Locale.US, "%,d %s, %,d %s",
                totals[0], totals[0] == 1 ? "file" : "files", totals[1], totals[1] == 1 ? "folder" : "folders");
    }

    /** Dates, attributes and picture size of a single item. Runs in the background. */
    private void details(Fs fs, Loc item, Entry e, TextView modified, TextView attributes,
            TextView dimensions) {
        List<String> flags = new ArrayList<>();
        if (PathUtil.name(item.path).startsWith(".")) flags.add("Hidden");
        if (LocalFs.ID.equals(item.fs) && !new File(item.path).canWrite()) flags.add("Read-only");
        if (e.link) flags.add("Link");
        String when = Format.longDate(e.modified);
        main.post(() -> {
            if (modified != null) modified.setText(when.isEmpty() ? "Unknown" : when);
            if (attributes != null) attributes.setText(flags.isEmpty() ? "Normal" : TextUtils.join(", ", flags));
        });
        if (dimensions == null) return;
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        try (InputStream in = fs.openRead(item.path)) {
            BitmapFactory.decodeStream(in, null, bounds);
        } catch (IOException | RuntimeException ignored) {
            // Shown as unknown.
        }
        String text = bounds.outWidth > 0 ? bounds.outWidth + " × " + bounds.outHeight + " pixels" : "Unknown";
        main.post(() -> dimensions.setText(text));
    }

    private void fillDrive() {
        Loc root = items.get(0);
        boolean local = LocalFs.ID.equals(root.fs);
        row(general, "Type:", local ? "Drive" : "Network shared folder");
        row(general, "Path:", path(root));
        line(general);
        TextView used = local ? row(general, "Used space:", "…") : null;
        TextView free = row(general, "Free space:", "…");
        TextView capacity = local ? row(general, "Capacity:", "…") : null;
        ProgressBar bar = null;
        if (local) {
            bar = new ProgressBar(host, null, android.R.attr.progressBarStyleHorizontal);
            bar.setMax(1000);
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(18));
            p.topMargin = dp(8);
            general.addView(bar, p);
        }
        ProgressBar usage = bar;
        WORK.execute(() -> {
            long available = -1;
            long total = 0;
            try {
                Fs fs = places().fs(root.fs);
                if (fs != null) available = fs.freeSpace(root.path);
                if (local) total = new File(root.path).getTotalSpace();
            } catch (RuntimeException | LinkageError ignored) {
                // Shown as unavailable.
            }
            long left = available;
            long whole = total;
            main.post(() -> {
                free.setText(left < 0 ? "Unavailable" : Format.exactSize(left));
                if (!local) return;
                boolean known = whole > 0 && left >= 0;
                used.setText(known ? Format.exactSize(whole - left) : "Unavailable");
                capacity.setText(whole > 0 ? Format.exactSize(whole) : "Unavailable");
                if (known) usage.setProgress((int) ((whole - left) * 1000 / whole));
            });
        });
    }

    // ---- Checksums

    private void fillChecksums() {
        Loc item = items.get(0);
        TextView status = Ui.text(host, "Calculating…", 12, Ui.DIM);
        checksums.addView(status);
        ProgressBar bar = new ProgressBar(host, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(1000);
        checksums.addView(bar, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(16)));
        long length = Math.max(1, entries.get(0).size);
        Runnable tick = new Runnable() {
            @Override public void run() {
                if (hashing.isCancelled() || bar.getVisibility() != View.VISIBLE) return;
                bar.setProgress((int) Math.min(1000, hashing.doneBytes() * 1000 / length));
                main.postDelayed(this, 200);
            }
        };
        main.post(tick);
        WORK.execute(() -> {
            Map<String, String> sums = null;
            String problem = null;
            try {
                Fs fs = places().fs(item.fs);
                if (fs == null) throw new IOException("That network share is no longer saved");
                try (InputStream in = fs.openRead(item.path)) {
                    sums = Checksums.of(in, hashing);
                }
            } catch (Progress.Cancelled e) {
                return;
            } catch (IOException | RuntimeException | LinkageError e) {
                problem = String.valueOf(e.getMessage());
            }
            Map<String, String> result = sums;
            String failed = problem;
            main.post(() -> {
                bar.setVisibility(View.GONE);
                if (result == null) {
                    status.setText("Couldn't read the file. " + failed);
                    status.setSingleLine(false);
                    return;
                }
                status.setText("Compare these with the values listed for the file you expect.");
                status.setSingleLine(false);
                for (Map.Entry<String, String> sum : result.entrySet()) sum(sum.getKey(), sum.getValue());
            });
        });
    }

    private void sum(String kind, String value) {
        line(checksums);
        LinearLayout row = new LinearLayout(host);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.addView(Ui.text(host, kind, 12, Ui.DIM), new LinearLayout.LayoutParams(dp(62),
                LinearLayout.LayoutParams.WRAP_CONTENT));
        TextView text = Ui.text(host, value, 11, Ui.TEXT);
        text.setTypeface(Typeface.MONOSPACE);
        text.setSingleLine(false);
        row.addView(text, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        TextView copy = Ui.button(host, "Copy", () -> {
            ClipboardManager clipboard = (ClipboardManager) host.getSystemService(Context.CLIPBOARD_SERVICE);
            clipboard.setPrimaryClip(ClipData.newPlainText(kind, value));
            Ui.toast(host, kind + " copied");
        });
        copy.setTextSize(11);
        copy.setPadding(dp(8), dp(2), dp(8), dp(2));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        p.setMarginStart(dp(6));
        row.addView(copy, p);
        checksums.addView(row);
    }

    /** The picture of what is described: one icon, or a pile for several items. */
    private static final class IconView extends View {
        private final MainActivity host;
        private final IconPainter painter;
        private final List<Entry> entries;
        private final Loc folder;

        IconView(MainActivity host, List<Entry> entries, Loc folder) {
            super(host);
            this.host = host;
            this.painter = new IconPainter(host);
            this.entries = entries;
            this.folder = folder;
        }

        @Override protected void onDraw(Canvas canvas) {
            int layers = Math.min(3, entries.size());
            int step = getWidth() / 10;
            int size = Math.min(getWidth(), getHeight()) - step * (layers - 1);
            for (int i = layers - 1; i >= 0; i--) {
                Entry e = entries.get(i);
                painter.draw(canvas, e, e.at(folder), host.thumbs(), this::invalidate,
                        step * i, step * (layers - 1 - i), size);
            }
        }
    }
}
