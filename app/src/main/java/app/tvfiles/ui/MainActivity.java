package app.tvfiles.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import app.tvfiles.App;
import app.tvfiles.Jobs;
import app.tvfiles.core.Entry;
import app.tvfiles.core.Format;
import app.tvfiles.core.Json;
import app.tvfiles.core.Loc;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** The two-pane screen, the transfer bar and drag and drop between panes. */
public final class MainActivity extends Activity {
    private final PaneView[] panes = new PaneView[2];
    private final Handler handler = new Handler(Looper.getMainLooper());
    private PaneView active;
    private Thumbs thumbs;
    private Actions actions;
    private FrameLayout root;
    private LinearLayout jobBar;
    private TextView jobText;
    private ProgressBar jobProgress;
    private TextView jobCancel;
    private Jobs.Job shownJob;
    private int seenGeneration;
    private int meta;
    private long backPressed;
    private AlertDialog permission;

    private TextView ghost;
    private Loc dragFrom;
    private List<String> dragNames;
    private PaneView dragOver;
    private float dragX, dragY;

    private final BroadcastReceiver mounts = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            reloadBoth();
        }
    };

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            updateJobs();
            handler.postDelayed(this, 300);
        }
    };

    private final Runnable dragScroll = new Runnable() {
        @Override public void run() {
            if (dragNames == null) return;
            if (dragOver != null) {
                int[] at = new int[2];
                dragOver.files.getLocationOnScreen(at);
                if (dragOver.files.autoScroll(dragY - at[1])) dragTarget(dragX, dragY);
            }
            handler.postDelayed(this, 30);
        }
    };

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        thumbs = new Thumbs(this);
        actions = new Actions(this);

        root = new FrameLayout(this);
        root.setBackgroundColor(Ui.BG);
        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        // A margin keeps content clear of TV overscan.
        column.setPadding(Ui.dp(this, 12), Ui.dp(this, 8), Ui.dp(this, 12), Ui.dp(this, 8));
        root.addView(column);

        LinearLayout row = new LinearLayout(this);
        for (int i = 0; i < 2; i++) {
            panes[i] = new PaneView(this);
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1);
            if (i == 1) p.setMarginStart(Ui.dp(this, 6));
            row.addView(panes[i], p);
        }
        column.addView(row, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));

        jobBar = new LinearLayout(this);
        jobBar.setGravity(Gravity.CENTER_VERTICAL);
        jobBar.setPadding(0, Ui.dp(this, 4), 0, 0);
        jobText = Ui.text(this, "", 12, Ui.TEXT);
        jobBar.addView(jobText, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        jobProgress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        jobProgress.setMax(1000);
        jobBar.addView(jobProgress, new LinearLayout.LayoutParams(Ui.dp(this, 200),
                LinearLayout.LayoutParams.WRAP_CONTENT));
        jobBar.addView(Ui.gap(this, 8));
        jobCancel = Ui.button(this, "Cancel", () -> {
            if (shownJob != null) shownJob.cancel();
        });
        jobBar.addView(jobCancel);
        jobBar.setVisibility(View.GONE);
        column.addView(jobBar);

        ghost = Ui.text(this, "", 13, 0xFFFFFFFF);
        ghost.setBackgroundColor(0xEE2F66C8);
        ghost.setPadding(Ui.dp(this, 10), Ui.dp(this, 6), Ui.dp(this, 10), Ui.dp(this, 6));
        ghost.setMaxWidth(Ui.dp(this, 320));
        ghost.setVisibility(View.GONE);
        root.addView(ghost, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT));

        restore();
        setContentView(root);
        root.getViewTreeObserver().addOnGlobalFocusChangeListener((old, now) -> {
            for (View v = now; v != null; v = v.getParent() instanceof View ? (View) v.getParent() : null) {
                if (v instanceof PaneView) setActive((PaneView) v);
            }
        });
        active.files.requestFocus();
        seenGeneration = App.get().jobs().generation();

        IntentFilter filter = new IntentFilter(Intent.ACTION_MEDIA_MOUNTED);
        filter.addAction(Intent.ACTION_MEDIA_UNMOUNTED);
        filter.addAction(Intent.ACTION_MEDIA_REMOVED);
        filter.addDataScheme("file");
        registerReceiver(mounts, filter, Context.RECEIVER_NOT_EXPORTED);
    }

    private void restore() {
        List<?> saved = null;
        long which = 0;
        try {
            String text = App.get().settings().tabs();
            if (text != null) {
                Map<String, Object> m = Json.object(Json.parse(text));
                if (m.get("panes") instanceof List) saved = (List<?>) m.get("panes");
                which = Json.number(m, "active", 0);
            }
        } catch (IllegalArgumentException ignored) {
            // Start fresh.
        }
        for (int i = 0; i < 2; i++) {
            Object pane = saved != null && saved.size() > i ? saved.get(i) : null;
            panes[i].restore(pane instanceof Map ? Json.object(pane) : null);
        }
        setActive(panes[which == 1 ? 1 : 0]);
    }

    private void save() {
        List<Object> list = new ArrayList<>();
        for (PaneView p : panes) list.add(p.save());
        App.get().settings().setTabs(Json.write(Json.map("active", active == panes[1] ? 1 : 0, "panes", list)));
    }

    @Override protected void onResume() {
        super.onResume();
        reloadBoth();
        handler.post(tick);
        checkPermission();
    }

    @Override protected void onPause() {
        handler.removeCallbacks(tick);
        dragCancel();
        save();
        super.onPause();
    }

    @Override protected void onDestroy() {
        unregisterReceiver(mounts);
        super.onDestroy();
    }

    private void checkPermission() {
        if (Environment.isExternalStorageManager()) {
            if (permission != null) permission.dismiss();
            permission = null;
            return;
        }
        if (permission != null && permission.isShowing()) return;
        permission = new AlertDialog.Builder(this)
                .setTitle("Allow access to all files")
                .setMessage("TV Files needs \"All files access\" to manage your storage.\n\n"
                        + adbHelp())
                .setPositiveButton("Open settings", (d, w) -> openPermissionSettings())
                .setNegativeButton("Later", null)
                .show();
    }

    private String adbHelp() {
        return "If your TV has no settings screen for this, run once from a computer:\n"
                + "adb shell appops set " + getPackageName() + " MANAGE_EXTERNAL_STORAGE allow";
    }

    private void openPermissionSettings() {
        try {
            startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Uri.parse("package:" + getPackageName())));
        } catch (ActivityNotFoundException | SecurityException first) {
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
            } catch (ActivityNotFoundException | SecurityException second) {
                Ui.message(this, "No settings screen", adbHelp());
            }
        }
    }

    // ---- Panes

    Actions actions() { return actions; }
    Thumbs thumbs() { return thumbs; }
    int metaState() { return meta; }
    PaneView other(PaneView pane) { return pane == panes[0] ? panes[1] : panes[0]; }

    void setActive(PaneView pane) {
        active = pane;
        for (PaneView p : panes) p.setActive(p == pane);
        App.get().share().setCurrentFolder(pane.tab().loc);
    }

    void focusSide(PaneView from, int side) {
        if (panes[side] != from) panes[side].files.requestFocus();
    }

    void focusJobBar() {
        if (jobBar.getVisibility() == View.VISIBLE) jobCancel.requestFocus();
    }

    void redraw() {
        for (PaneView p : panes) p.files.invalidate();
    }

    void reloadBoth() {
        thumbs.forgetFailures();
        for (PaneView p : panes) p.reload();
    }

    /** Redraws both panes after a setting that affects them. */
    void refreshBoth() {
        reloadBoth();
    }

    private void updateJobs() {
        Jobs jobs = App.get().jobs();
        App.get().share().setCurrentFolder(active.tab().loc);
        List<Jobs.Job> list = jobs.active();
        shownJob = null;
        for (Jobs.Job j : list) {
            if (j.running()) {
                shownJob = j;
                break;
            }
        }
        if (shownJob == null) {
            if (jobCancel.isFocused()) active.files.requestFocus();
            jobBar.setVisibility(View.GONE);
        } else {
            long total = shownJob.totalBytes();
            long done = shownJob.doneBytes();
            String amount = total > 0 ? "  " + Format.size(done) + " of " + Format.size(total)
                    : done > 0 ? "  " + Format.size(done) : "";
            String more = list.size() > 1 ? "  (+" + (list.size() - 1) + " more)" : "";
            jobText.setText(shownJob.title + "  •  " + shownJob.current() + amount + more);
            jobProgress.setIndeterminate(total <= 0);
            if (total > 0) jobProgress.setProgress((int) Math.min(1000, done * 1000 / total));
            jobBar.setVisibility(View.VISIBLE);
        }
        if (jobs.generation() != seenGeneration) {
            seenGeneration = jobs.generation();
            reloadBoth();
        }
        for (String report : jobs.takeReports()) {
            if (report.contains("\n")) Ui.message(this, "Finished with problems", report);
            else Ui.toast(this, report);
        }
    }

    // ---- Keys

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        meta = event.getMetaState();
        int key = event.getKeyCode();
        boolean down = event.getAction() == KeyEvent.ACTION_DOWN;
        // Some TVs report the right mouse button as Back.
        if (key == KeyEvent.KEYCODE_BACK && event.isFromSource(InputDevice.SOURCE_MOUSE)) {
            if (!down) active.files.contextFromMouse();
            return true;
        }
        if (key == KeyEvent.KEYCODE_ESCAPE && dragNames != null) {
            if (down) dragCancel();
            return true;
        }
        if (key == KeyEvent.KEYCODE_TAB) {
            if (down) other(active).files.requestFocus();
            return true;
        }
        if (down && event.isCtrlPressed() && key == KeyEvent.KEYCODE_T) {
            active.newTab();
            return true;
        }
        if (down && event.isCtrlPressed() && key == KeyEvent.KEYCODE_W) {
            active.close(active.currentTab());
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        meta = 0;
    }

    @Override @SuppressWarnings("deprecation")
    public void onBackPressed() {
        if (dragNames != null) {
            dragCancel();
        } else if (active.tab().selection.marking() || active.tab().selection.count() > 1) {
            active.tab().selection.clear();
            active.updateStatus();
            redraw();
        } else if (!active.files.isFocused()) {
            active.files.requestFocus();
        } else if (active.canGoUp()) {
            active.up();
        } else if (System.currentTimeMillis() - backPressed < 2500) {
            super.onBackPressed();
        } else {
            backPressed = System.currentTimeMillis();
            Ui.toast(this, "Press Back again to exit");
        }
    }

    // ---- Drag and drop

    private static final class Drop {
        PaneView pane;
        Loc folder;
        int item = -1;
        int tab = -1;
    }

    void dragStart(PaneView pane, float rawX, float rawY) {
        List<Entry> targets = pane.tab().selection.targets();
        if (targets.isEmpty()) return;
        dragFrom = pane.tab().loc;
        dragNames = new ArrayList<>();
        for (Entry e : targets) dragNames.add(e.name);
        ghost.setVisibility(View.VISIBLE);
        dragMove(rawX, rawY, meta);
        handler.post(dragScroll);
    }

    void dragMove(float rawX, float rawY, int modifiers) {
        if (dragNames == null) return;
        dragX = rawX;
        dragY = rawY;
        String what = dragNames.size() == 1 ? dragNames.get(0) : dragNames.size() + " items";
        String how = (modifiers & KeyEvent.META_CTRL_ON) != 0 ? "Copy: "
                : (modifiers & KeyEvent.META_SHIFT_ON) != 0 ? "Move: " : "";
        ghost.setText(how + what);
        int[] origin = new int[2];
        root.getLocationOnScreen(origin);
        ghost.setTranslationX(rawX - origin[0] + Ui.dp(this, 14));
        ghost.setTranslationY(rawY - origin[1] + Ui.dp(this, 14));
        dragTarget(rawX, rawY);
    }

    /** Works out and highlights what is under the pointer. */
    private Drop dragTarget(float rawX, float rawY) {
        Drop drop = null;
        dragOver = null;
        for (PaneView pane : panes) {
            int tab = pane.tabAt(rawX, rawY);
            if (tab >= 0) {
                drop = new Drop();
                drop.pane = pane;
                drop.tab = tab;
                drop.folder = pane.tabLoc(tab);
            } else if (PaneView.contains(pane.files, rawX, rawY) && pane.tab().error == null) {
                int[] at = new int[2];
                pane.files.getLocationOnScreen(at);
                drop = new Drop();
                drop.pane = pane;
                drop.folder = pane.tab().loc;
                int item = pane.files.folderAt(rawX - at[0], rawY - at[1]);
                if (item >= 0) {
                    String name = pane.tab().selection.items().get(item).name;
                    // A dragged folder can't be dropped onto itself.
                    if (!(drop.folder.equals(dragFrom) && dragNames.contains(name))) {
                        drop.item = item;
                        drop.folder = drop.folder.child(name);
                    }
                }
                dragOver = pane;
            }
        }
        for (PaneView pane : panes) {
            boolean here = drop != null && drop.pane == pane;
            pane.showDropTab(here ? drop.tab : -1);
            pane.files.showDrop(here ? drop.item : -1, here && drop.tab < 0 && drop.item < 0);
        }
        return drop;
    }

    void dragEnd(float rawX, float rawY, int modifiers) {
        if (dragNames == null) return;
        Drop drop = dragTarget(rawX, rawY);
        Loc from = dragFrom;
        List<String> names = dragNames;
        dragCancel();
        if (drop == null) return;
        boolean ctrl = (modifiers & KeyEvent.META_CTRL_ON) != 0;
        boolean shift = (modifiers & KeyEvent.META_SHIFT_ON) != 0;
        if (drop.folder.equals(from) && !ctrl) return;
        Loc to = drop.folder;
        if (ctrl) {
            actions.transfer(from, names, to, false);
        } else if (shift) {
            actions.transfer(from, names, to, true);
        } else {
            String what = names.size() == 1 ? names.get(0) : names.size() + " items";
            new Ui.Menu()
                    .add("Copy here", () -> actions.transfer(from, names, to, false))
                    .add("Move here", () -> actions.transfer(from, names, to, true))
                    .add("Cancel", () -> { })
                    .show(this, what + " → " + App.get().places().title(to));
        }
    }

    void dragCancel() {
        dragNames = null;
        dragFrom = null;
        dragOver = null;
        handler.removeCallbacks(dragScroll);
        if (ghost == null) return;
        ghost.setVisibility(View.GONE);
        for (PaneView pane : panes) {
            pane.showDropTab(-1);
            pane.files.showDrop(-1, false);
        }
    }
}
