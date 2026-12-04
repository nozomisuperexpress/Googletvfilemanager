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
import android.os.SystemClock;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.widget.EditText;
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
import app.tvfiles.core.Undo;
import app.tvfiles.core.Virtual;
import app.tvfiles.localsend.Device;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The main screen: the sidebar, the two panes, the bars along the bottom, and the things that
 * cross between them, such as drag and drop, shortcuts and menus.
 */
public final class MainActivity extends Activity {
    private final PaneView[] panes = new PaneView[2];
    private final Handler handler = new Handler(Looper.getMainLooper());
    private PaneView active;
    private Thumbs thumbs;
    private Actions actions;
    private FrameLayout root;
    private LinearLayout content;
    private Sidebar sidebar;
    private LocalSendScreen localSend;
    private MenuOverlay menus;
    private CompareMode compare;
    /** The tabs-only view: the first pane across the whole width, holding every tab. */
    private boolean single;
    /** Set while comparing has split the tabs-only view in two. */
    private boolean singleAfterCompare;

    private LinearLayout jobBar;
    private TextView jobText;
    private ProgressBar jobProgress;
    private TextView jobCancel;
    private Jobs.Job shownJob;
    private LinearLayout undoBar;
    private TextView undoText;
    private TextView undoButton;
    private long undoUntil;
    private int seenOffers;
    private int seenGeneration;

    private int meta;
    private long backPressed;
    private AlertDialog permission;

    private boolean mouseInUse;
    private float pointerX, pointerY;
    private long sideBackAt, secondaryAt;

    private DragView ghost;
    private List<Loc> dragItems;
    private Loc dragFrom;
    private PaneView dragSource;
    private PaneView dragOver;
    private float dragX, dragY;
    private boolean dragFolders;
    /** The tab the drag is resting on, which opens after a moment. */
    private PaneView springPane;
    private int springTab = -1;

    private final BroadcastReceiver mounts = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            reloadBoth();
        }
    };

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            updateJobs();
            sidebar.update();
            localSend.update();
            handler.postDelayed(this, 300);
        }
    };

    private static final long SPRING_MS = 700;

    private final Runnable spring = () -> {
        if (dragItems == null || springPane == null || springTab >= springPane.tabCount()) return;
        springPane.select(springTab);
        springPane = null;
        springTab = -1;
        // The highlight follows once the new folder has been laid out.
        handler.postDelayed(() -> {
            if (dragItems != null) refreshDrag(meta);
        }, 60);
    };

    private final Runnable dragScroll = new Runnable() {
        @Override public void run() {
            if (dragItems == null) return;
            if (dragOver != null) {
                int[] at = new int[2];
                dragOver.files.getLocationOnScreen(at);
                if (dragOver.files.autoScroll(dragY - at[1])) refreshDrag(meta);
            }
            for (PaneView p : panes) if (p.autoScrollTabs(dragX, dragY)) refreshDrag(meta);
            handler.postDelayed(this, 30);
        }
    };

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        thumbs = new Thumbs(this);
        actions = new Actions(this);

        root = new FrameLayout(this);
        root.setBackgroundColor(Ui.BG);
        content = new LinearLayout(this);
        root.addView(content);

        sidebar = new Sidebar(this);
        content.addView(sidebar, new LinearLayout.LayoutParams(Ui.dp(this, 150),
                LinearLayout.LayoutParams.MATCH_PARENT));

        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        content.addView(column, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1));

        LinearLayout row = new LinearLayout(this);
        for (int i = 0; i < 2; i++) {
            panes[i] = new PaneView(this);
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.MATCH_PARENT, 1);
            if (i == 1) p.setMarginStart(Ui.dp(this, 2));
            row.addView(panes[i], p);
        }
        compare = new CompareMode(this, panes);
        column.addView(compare.bar);
        column.addView(row, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));

        jobBar = bar();
        jobText = Ui.text(this, "", 12, Ui.TEXT);
        jobBar.addView(jobText, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        jobProgress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        jobProgress.setMax(1000);
        jobBar.addView(jobProgress, new LinearLayout.LayoutParams(Ui.dp(this, 200),
                LinearLayout.LayoutParams.WRAP_CONTENT));
        jobCancel = Ui.button(this, "Cancel", () -> {
            if (shownJob != null) shownJob.cancel();
        });
        LinearLayout.LayoutParams after = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        after.setMarginStart(Ui.dp(this, 8));
        jobBar.addView(jobCancel, after);
        column.addView(jobBar);

        undoBar = bar();
        undoText = Ui.text(this, "", 12, Ui.TEXT);
        undoBar.addView(undoText, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        undoButton = Ui.button(this, "Undo", () -> {
            hideUndo();
            actions.undo();
        });
        undoButton.setCompoundDrawablesRelativeWithIntrinsicBounds(R_UNDO, 0, 0, 0);
        undoButton.setCompoundDrawablePadding(Ui.dp(this, 6));
        undoBar.addView(undoButton);
        column.addView(undoBar);

        localSend = new LocalSendScreen(this);
        localSend.setVisibility(View.GONE);
        root.addView(localSend);

        menus = new MenuOverlay(this);
        root.addView(menus);

        ghost = new DragView(this);
        ghost.setVisibility(View.GONE);
        root.addView(ghost);

        seenOffers = App.get().undoOffers();
        restore();
        setContentView(root);
        applySettings();
        hideSystemBars();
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

    private static final int R_UNDO = app.tvfiles.R.drawable.ic_undo;

    private LinearLayout bar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(Ui.BAR);
        bar.setPadding(Ui.dp(this, 8), Ui.dp(this, 3), Ui.dp(this, 8), Ui.dp(this, 3));
        bar.setVisibility(View.GONE);
        return bar;
    }

    /** Applies the screen margin and sidebar width. */
    void applySettings() {
        app.tvfiles.Settings s = App.get().settings();
        DisplayMetrics screen = getResources().getDisplayMetrics();
        int x = screen.widthPixels * s.margin() / 100;
        int y = screen.heightPixels * s.margin() / 100;
        root.setPadding(x, y, x, y);
        sidebar.getLayoutParams().width = Ui.dp(this, s.sidebarNarrow() ? 40 : 150);
        sidebar.requestLayout();
        sidebar.rebuild();
    }

    private void hideSystemBars() {
        getWindow().setDecorFitsSystemWindows(false);
        WindowInsetsController controller = getWindow().getInsetsController();
        if (controller == null) return;
        controller.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
        controller.hide(WindowInsets.Type.systemBars());
    }

    private void restore() {
        List<?> saved = null;
        long which = 0;
        boolean alone = false;
        try {
            String text = App.get().settings().tabs();
            if (text != null) {
                Map<String, Object> m = Json.object(Json.parse(text));
                if (m.get("panes") instanceof List) saved = (List<?>) m.get("panes");
                which = Json.number(m, "active", 0);
                alone = Boolean.TRUE.equals(m.get("single"));
            }
        } catch (IllegalArgumentException ignored) {
            // Start fresh.
        }
        for (int i = 0; i < 2; i++) {
            Object pane = saved != null && saved.size() > i ? saved.get(i) : null;
            panes[i].restore(pane instanceof Map ? Json.object(pane) : null);
        }
        if (alone) {
            single = true;
            // Two panes saved means the app closed while they were being compared.
            if (saved != null && saved.size() > 1 && saved.get(1) instanceof Map) {
                panes[0].merge(panes[1], which == 1);
            }
            panes[1].setVisibility(View.GONE);
            panes[0].arrange(true);
        }
        setActive(panes[which == 1 && !single ? 1 : 0]);
    }

    private void save() {
        List<Object> list = new ArrayList<>();
        list.add(panes[0].save());
        list.add(single ? null : panes[1].save());
        App.get().settings().setTabs(Json.write(Json.map("active", active == panes[1] ? 1 : 0,
                "panes", list, "single", single || singleAfterCompare)));
    }

    /** Folder sizes arrive one by one; the screen takes them a few at a time. */
    private boolean sizesWaiting;
    private final Runnable showSizes = () -> {
        sizesWaiting = false;
        for (PaneView p : panes) p.sizesChanged();
    };

    private void sizesArrived() {
        handler.post(() -> {
            if (sizesWaiting) return;
            sizesWaiting = true;
            handler.postDelayed(showSizes, 250);
        });
    }

    void toggleFolderSizes() {
        boolean on = !App.get().settings().folderSizes();
        App.get().settings().setFolderSizes(on);
        if (!on) App.get().sizes().stop();
        for (PaneView p : panes) p.sizesToggled();
    }

    @Override protected void onResume() {
        super.onResume();
        App.get().sizes().setListener(this::sizesArrived);
        reloadBoth();
        // Apps may have been installed or removed meanwhile.
        sidebar.appsChanged();
        handler.post(tick);
        App.get().share().search();
        checkPermission();
    }

    @Override protected void onPause() {
        handler.removeCallbacks(tick);
        App.get().sizes().setListener(null);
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

    // ---- Panes and focus

    Actions actions() { return actions; }
    Thumbs thumbs() { return thumbs; }
    CompareMode compare() { return compare; }
    void compareToggled() { sidebar.rebuild(); }
    void appsChanged() { sidebar.appsChanged(); }
    void sharingChanged() { sidebar.rebuild(); }
    int metaState() { return meta; }
    PaneView activePane() { return active; }
    PaneView other(PaneView pane) { return pane == panes[0] ? panes[1] : panes[0]; }
    boolean single() { return single; }

    /** Switches between two panes and the tabs-only view. */
    void setSingle(boolean on) {
        dragCancel();
        singleAfterCompare = false;
        if (compare.on()) compare.toggle();
        if (single != on) arrange(on);
    }

    void beforeCompare() {
        if (!single) return;
        arrange(false);
        singleAfterCompare = true;
    }

    void afterCompare() {
        if (!singleAfterCompare) return;
        singleAfterCompare = false;
        arrange(true);
    }

    private void arrange(boolean on) {
        menus.close();
        boolean right = active == panes[1];
        single = on;
        if (on) {
            // The first pane becomes the active one before the other disappears.
            setActive(panes[0]);
            panes[0].merge(panes[1], right);
            panes[1].setVisibility(View.GONE);
        } else {
            panes[1].setVisibility(View.VISIBLE);
            right = panes[0].split(panes[1]);
        }
        for (PaneView p : panes) p.arrange(on);
        PaneView shown = panes[!on && right ? 1 : 0];
        setActive(shown);
        shown.files.requestFocus();
        sidebar.rebuild();
    }

    void setActive(PaneView pane) {
        active = pane;
        for (PaneView p : panes) p.setActive(p == pane);
        App.get().share().setCurrentFolder(pane.tab().loc);
    }

    void focusFiles() { active.files.requestFocus(); }

    void focusLeft(PaneView from) {
        if (from == panes[0]) sidebar.focusIn();
        else panes[0].files.requestFocus();
    }

    void focusRight(PaneView from) {
        if (from == panes[0] && !single) panes[1].files.requestFocus();
    }

    void focusBottomBar() {
        if (undoBar.getVisibility() == View.VISIBLE) undoButton.requestFocus();
        else if (jobBar.getVisibility() == View.VISIBLE) jobCancel.requestFocus();
    }

    void redraw() {
        for (PaneView p : panes) p.redraw();
        if (ghost != null) ghost.invalidate();
    }

    void reloadBoth() {
        thumbs.forgetFailures();
        App.get().sizes().invalidate();
        for (PaneView p : panes) p.reload();
        sidebar.refreshSpace();
    }

    // ---- Quitting

    /** Closes the app entirely: nothing keeps running or receiving afterwards. */
    void quit() {
        int running = App.get().jobs().active().size();
        boolean background = App.get().settings().background();
        boolean sharing = App.get().web().on();
        if (running == 0 && !background && !sharing) {
            close();
            return;
        }
        StringBuilder message = new StringBuilder();
        if (running > 0) {
            message.append(running == 1 ? "A transfer is" : running + " transfers are")
                    .append(" still in progress and will be stopped.");
        }
        if (background) {
            message.append(message.length() > 0 ? "\n\n" : "")
                    .append("Receiving in the background stops until TV Files is opened again.");
        }
        if (sharing) {
            message.append(message.length() > 0 ? "\n\n" : "").append("Sharing to PC is turned off.");
        }
        new AlertDialog.Builder(this)
                .setTitle("Quit TV Files?")
                .setMessage(message)
                .setPositiveButton("Quit", (d, w) -> close())
                .setNeutralButton("Hide, keep running", (d, w) -> moveTaskToBack(true))
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void close() {
        save();
        App.get().quit();
        finishAndRemoveTask();
    }

    // ---- LocalSend

    void showLocalSend(List<Loc> files) {
        menus.close();
        content.setVisibility(View.INVISIBLE);
        localSend.setVisibility(View.VISIBLE);
        localSend.open(files);
    }

    void hideLocalSend() {
        localSend.setVisibility(View.GONE);
        content.setVisibility(View.VISIBLE);
        focusFiles();
    }

    private boolean localSendOpen() { return localSend.getVisibility() == View.VISIBLE; }

    // ---- Menus

    /** Shows a menu in the style that suits what was last used: mouse or remote. */
    void showMenu(MenuList menu, String title) {
        if (mouseInUse) menus.show(menu, pointerX, pointerY, false);
        else menu.showLarge(this, title);
    }

    void showPopup(MenuList menu, float rawX, float rawY, boolean fromKeys) {
        menus.show(menu, rawX, rawY, fromKeys);
    }

    boolean mouseInUse() { return mouseInUse; }

    // ---- Jobs and undo

    private void hideUndo() {
        if (undoButton.isFocused()) focusFiles();
        undoBar.setVisibility(View.GONE);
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
            if (jobCancel.isFocused()) focusFiles();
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
        long now = SystemClock.uptimeMillis();
        if (App.get().undoOffers() != seenOffers) {
            seenOffers = App.get().undoOffers();
            Undo.Step step = App.get().undo().peek();
            if (step != null) {
                undoText.setText(step.title());
                undoBar.setVisibility(View.VISIBLE);
                undoUntil = now + 10000;
            }
        } else if (undoBar.getVisibility() == View.VISIBLE && now > undoUntil && !undoButton.isFocused()) {
            hideUndo();
        }
        for (String report : jobs.takeReports()) {
            if (report.contains("\n")) Ui.message(this, "Finished with problems", report);
            else if (undoBar.getVisibility() == View.VISIBLE) undoText.setText(report);
            else Ui.toast(this, report);
        }
    }

    // ---- Keys and pointer

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        meta = event.getMetaState();
        int key = event.getKeyCode();
        boolean down = event.getAction() == KeyEvent.ACTION_DOWN;
        if (key == KeyEvent.KEYCODE_DPAD_CENTER || key == KeyEvent.KEYCODE_BUTTON_A) mouseInUse = false;
        // Mouse side buttons, and the right button on TVs that report it as Back.
        if ((key == KeyEvent.KEYCODE_BACK || key == KeyEvent.KEYCODE_FORWARD)
                && event.isFromSource(InputDevice.SOURCE_MOUSE)) {
            if (!down) mouseKey(key);
            return true;
        }
        if (menus.isOpen()) return menus.key(event);
        if (dragItems != null) {
            if (key == KeyEvent.KEYCODE_ESCAPE || key == KeyEvent.KEYCODE_BACK) {
                if (down) dragCancel();
            } else {
                refreshDrag(meta);
            }
            return true;
        }
        if (localSendOpen()) {
            if (key == KeyEvent.KEYCODE_ESCAPE) {
                if (!down) hideLocalSend();
                return true;
            }
            return super.dispatchKeyEvent(event);
        }
        for (PaneView p : panes) {
            if (!p.renaming()) continue;
            if (key == KeyEvent.KEYCODE_ESCAPE || key == KeyEvent.KEYCODE_BACK) {
                if (down) p.endRename(false);
                return true;
            }
            return super.dispatchKeyEvent(event);
        }
        if (getCurrentFocus() instanceof EditText) return super.dispatchKeyEvent(event);
        Runnable shortcut = shortcut(event);
        if (shortcut != null) {
            if (down && event.getRepeatCount() == 0) shortcut.run();
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    private Runnable shortcut(KeyEvent event) {
        boolean ctrl = event.isCtrlPressed();
        boolean shift = event.isShiftPressed();
        boolean alt = event.isAltPressed();
        PaneView p = active;
        switch (event.getKeyCode()) {
            case KeyEvent.KEYCODE_TAB:
                if (ctrl || single) return () -> p.cycle(shift ? -1 : 1);
                return () -> other(p).files.requestFocus();
            case KeyEvent.KEYCODE_D:
                return ctrl ? () -> setSingle(!single) : null;
            case KeyEvent.KEYCODE_C:
                return ctrl ? () -> actions.copy(p) : null;
            case KeyEvent.KEYCODE_X:
                return ctrl ? () -> actions.cut(p) : null;
            case KeyEvent.KEYCODE_V:
                return ctrl ? () -> actions.paste(p) : null;
            case KeyEvent.KEYCODE_Z:
                return ctrl ? () -> {
                    hideUndo();
                    actions.undo();
                } : null;
            case KeyEvent.KEYCODE_A:
                return ctrl ? () -> actions.selectAll(p) : null;
            case KeyEvent.KEYCODE_T:
                return ctrl ? () -> p.newTab() : null;
            case KeyEvent.KEYCODE_W:
                return ctrl ? () -> p.close(p.currentTab()) : null;
            case KeyEvent.KEYCODE_F:
                return ctrl ? () -> actions.search(p) : null;
            case KeyEvent.KEYCODE_N:
                return ctrl && shift ? () -> actions.newFolder(p) : null;
            case KeyEvent.KEYCODE_E:
                return ctrl ? compare::toggle : null;
            case KeyEvent.KEYCODE_Q:
                return ctrl ? this::quit : null;
            case KeyEvent.KEYCODE_F2:
                return () -> actions.rename(p);
            case KeyEvent.KEYCODE_F5:
                return this::reloadBoth;
            case KeyEvent.KEYCODE_F10:
                return shift ? () -> actions.keyboardMenu(p) : null;
            case KeyEvent.KEYCODE_FORWARD_DEL:
                return () -> actions.deleteSelected(p, shift);
            case KeyEvent.KEYCODE_DEL:
                return p::up;
            case KeyEvent.KEYCODE_DPAD_LEFT:
                return alt ? p::back : null;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                return alt ? p::forward : null;
            case KeyEvent.KEYCODE_ENTER:
                return alt ? () -> actions.propertiesOfSelection(p) : null;
            default:
                return null;
        }
    }

    private PaneView paneUnderPointer() {
        for (PaneView p : panes) if (PaneView.contains(p, pointerX, pointerY)) return p;
        return active;
    }

    private void mouseKey(int key) {
        long now = SystemClock.uptimeMillis();
        if (key == KeyEvent.KEYCODE_FORWARD) {
            if (!localSendOpen()) paneUnderPointer().forward();
        } else if (now - sideBackAt < 3000) {
            sideBackAt = 0;
            if (menus.isOpen()) menus.close();
            else if (localSendOpen()) hideLocalSend();
            else paneUnderPointer().back();
        } else if (now - secondaryAt > 700) {
            // A right click that arrived only as a key.
            mouseInUse = true;
            if (menus.isOpen()) {
                menus.close();
                return;
            }
            if (localSendOpen()) return;
            for (PaneView p : panes) {
                if (PaneView.contains(p.files, pointerX, pointerY)) {
                    p.files.contextAt(pointerX, pointerY);
                    return;
                }
                if (p.deleteAt(pointerX, pointerY)) {
                    actions.deleteMenu(p);
                    return;
                }
                int tab = p.tabAt(pointerX, pointerY);
                if (tab >= 0) {
                    actions.tabMenu(p, tab);
                    return;
                }
            }
            sidebar.contextAt(pointerX, pointerY);
        }
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        pointerX = event.getRawX();
        pointerY = event.getRawY();
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            mouseInUse = true;
            if ((event.getButtonState() & MotionEvent.BUTTON_SECONDARY) != 0) {
                secondaryAt = SystemClock.uptimeMillis();
            }
        }
        return super.dispatchTouchEvent(event);
    }

    @Override public boolean dispatchGenericMotionEvent(MotionEvent event) {
        if (event.isFromSource(InputDevice.SOURCE_CLASS_POINTER)) {
            pointerX = event.getRawX();
            pointerY = event.getRawY();
            if (event.getActionMasked() == MotionEvent.ACTION_BUTTON_PRESS) {
                if (event.getActionButton() == MotionEvent.BUTTON_BACK) {
                    sideBackAt = SystemClock.uptimeMillis();
                }
                if (event.getActionButton() == MotionEvent.BUTTON_SECONDARY) {
                    secondaryAt = SystemClock.uptimeMillis();
                }
            }
        }
        return super.dispatchGenericMotionEvent(event);
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        meta = 0;
        if (focused) hideSystemBars();
    }

    @Override @SuppressWarnings("deprecation")
    public void onBackPressed() {
        if (menus.isOpen()) {
            menus.close();
        } else if (localSendOpen()) {
            hideLocalSend();
        } else if (dragItems != null) {
            dragCancel();
        } else if (active.tab().selection.marking() || active.tab().selection.count() > 1) {
            active.tab().selection.clear();
            active.updateStatus();
            redraw();
        } else if (!active.files.isFocused()) {
            focusFiles();
        } else if (Virtual.isVirtual(active.tab().loc)) {
            if (active.tab().history.canGoBack()) active.back();
            else active.navigate(App.get().places().home(), null);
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
        boolean trashButton;
        boolean newTab;
        Sidebar.Target side;
        Device device;
    }

    void dragStart(PaneView pane, Entry grabbed, int iconSize, float rawX, float rawY, int modifiers) {
        List<Entry> targets = new ArrayList<>(pane.tab().selection.targets());
        if (targets.isEmpty()) return;
        // The one under the pointer goes on top of the pile.
        if (targets.remove(grabbed)) targets.add(0, grabbed);
        dragSource = pane;
        dragFrom = pane.tab().loc;
        dragItems = new ArrayList<>();
        dragFolders = true;
        for (Entry e : targets) {
            dragItems.add(e.at(dragFrom));
            dragFolders &= e.dir;
        }
        ghost.start(targets, dragFrom, iconSize);
        dragMove(rawX, rawY, modifiers);
        handler.post(dragScroll);
    }

    void dragMove(float rawX, float rawY, int modifiers) {
        if (dragItems == null) return;
        dragX = rawX;
        dragY = rawY;
        refreshDrag(modifiers);
    }

    /** Updates the highlight and the picture and note that follow the pointer. */
    private void refreshDrag(int modifiers) {
        boolean copy = (modifiers & KeyEvent.META_CTRL_ON) != 0;
        Drop drop = dragTarget(dragX, dragY, copy);
        watchTabs();
        DragView.Effect effect = copy ? DragView.Effect.COPY : DragView.Effect.MOVE;
        String verb = copy ? "Copy to" : "Move to";
        String where = "";
        if (drop == null) {
            // Back over where they came from there is nothing to say.
            boolean home = PaneView.contains(dragSource.files, dragX, dragY)
                    && dragSource.tab().loc.equals(dragFrom);
            effect = home ? DragView.Effect.NONE : DragView.Effect.BLOCKED;
        } else if (drop.newTab) {
            effect = DragView.Effect.COPY;
            verb = "Open in";
            where = "a new tab";
        } else if (drop.device != null) {
            effect = DragView.Effect.COPY;
            verb = "Send to";
            where = drop.device.alias;
        } else if (Virtual.isTrash(drop.folder)) {
            effect = DragView.Effect.MOVE;
            verb = "Move to";
            where = "Trash";
        } else {
            where = App.get().places().title(drop.folder);
        }
        ghost.update(dragX, dragY, effect, verb, where);
    }

    /** Starts the countdown to opening a tab when the drag comes to rest on one. */
    private void watchTabs() {
        PaneView over = null;
        int index = -1;
        for (PaneView p : panes) {
            int tab = p.tabAt(dragX, dragY);
            if (tab >= 0 && tab != p.currentTab()) {
                over = p;
                index = tab;
            }
        }
        if (over == springPane && index == springTab) return;
        handler.removeCallbacks(spring);
        springPane = over;
        springTab = index;
        if (over != null) handler.postDelayed(spring, SPRING_MS);
    }

    /** Whether dropping the dragged items there would do something. */
    private boolean accepts(Loc folder, boolean copy) {
        if (Virtual.isSearch(folder)) return false;
        if (Virtual.isTrash(folder)) {
            for (Loc item : dragItems) if (!Virtual.insideTrash(item)) return true;
            return false;
        }
        if (Virtual.insideTrash(folder)) return false;
        boolean elsewhere = copy;
        for (Loc item : dragItems) {
            // A folder can't go into itself.
            if (item.fs.equals(folder.fs) && (folder.path + "/").startsWith(item.path + "/")) return false;
            elsewhere |= !item.parent().equals(folder);
        }
        return elsewhere;
    }

    /** Works out and highlights what is under the pointer. */
    private Drop dragTarget(float rawX, float rawY, boolean copy) {
        Drop drop = null;
        dragOver = null;
        for (PaneView pane : panes) {
            int tab = pane.tabAt(rawX, rawY);
            if (tab >= 0) {
                drop = new Drop();
                drop.pane = pane;
                drop.tab = tab;
                drop.folder = pane.tabLoc(tab);
            } else if (pane.addTabAt(rawX, rawY)) {
                // Only folders can be opened.
                if (dragFolders) {
                    drop = new Drop();
                    drop.pane = pane;
                    drop.newTab = true;
                }
            } else if (pane.trashAt(rawX, rawY)) {
                drop = new Drop();
                drop.pane = pane;
                drop.trashButton = true;
                drop.folder = Virtual.trash();
            } else if (PaneView.contains(pane.files, rawX, rawY)) {
                dragOver = pane;
                int[] at = new int[2];
                pane.files.getLocationOnScreen(at);
                int item = pane.files.folderAt(rawX - at[0], rawY - at[1]);
                if (item >= 0) {
                    Loc folder = pane.tab().selection.items().get(item).at(pane.tab().loc);
                    if (accepts(folder, copy)) {
                        drop = new Drop();
                        drop.pane = pane;
                        drop.item = item;
                        drop.folder = folder;
                    }
                }
                if (drop == null && pane.tab().error == null) {
                    drop = new Drop();
                    drop.pane = pane;
                    drop.folder = pane.tab().loc;
                }
            }
        }
        if (drop == null) {
            Sidebar.Target side = sidebar.targetAt(rawX, rawY);
            if (side != null) {
                drop = new Drop();
                drop.side = side;
                drop.device = side.device;
                drop.folder = side.folder;
            }
        }
        if (drop != null && drop.device == null && !drop.newTab && !accepts(drop.folder, copy)) drop = null;
        for (PaneView pane : panes) {
            boolean here = drop != null && drop.pane == pane;
            pane.showDropTab(here ? drop.tab : -1);
            pane.showDropTrash(here && drop.trashButton);
            pane.showDropAddTab(here && drop.newTab);
            pane.files.showDrop(here ? drop.item : -1,
                    here && drop.tab < 0 && drop.item < 0 && !drop.trashButton && !drop.newTab);
        }
        sidebar.showDrop(drop == null ? null : drop.side);
        return drop;
    }

    void dragEnd(float rawX, float rawY, int modifiers) {
        if (dragItems == null) return;
        boolean copy = (modifiers & KeyEvent.META_CTRL_ON) != 0;
        Drop drop = dragTarget(rawX, rawY, copy);
        List<Loc> items = dragItems;
        dragCancel();
        if (drop == null) return;
        if (drop.newTab) {
            for (Loc item : items) drop.pane.newTab(item);
        } else if (drop.device != null) actions.send(drop.device, items);
        else if (Virtual.isTrash(drop.folder)) actions.trash(items);
        else actions.transfer(items, drop.folder, !copy);
    }

    void dragCancel() {
        dragItems = null;
        dragOver = null;
        handler.removeCallbacks(dragScroll);
        handler.removeCallbacks(spring);
        springPane = null;
        springTab = -1;
        if (ghost == null) return;
        ghost.stop();
        for (PaneView pane : panes) {
            pane.showDropTab(-1);
            pane.showDropTrash(false);
            pane.showDropAddTab(false);
            pane.files.showDrop(-1, false);
        }
        sidebar.showDrop(null);
    }
}
