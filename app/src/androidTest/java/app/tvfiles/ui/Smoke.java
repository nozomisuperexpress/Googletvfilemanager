package app.tvfiles.ui;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Intent;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.os.Environment;
import android.os.SystemClock;
import android.util.Log;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.EditText;
import android.widget.ImageView;
import app.tvfiles.App;
import app.tvfiles.Settings;
import app.tvfiles.core.Compare;
import app.tvfiles.core.Entry;
import app.tvfiles.core.Loc;
import app.tvfiles.core.Virtual;
import app.tvfiles.localsend.Device;
import app.tvfiles.smb.ShareList;
import app.tvfiles.web.WebServer;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.Socket;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Drives the real app on an emulator with mouse and remote input and checks what happens to the
 * files. It needs no test libraries. A file share named "media" is expected on the computer
 * running the emulator.
 */
public final class Smoke extends Instrumentation {
    private static final String TAG = "Smoke";
    private static final int CTRL = KeyEvent.META_CTRL_ON | KeyEvent.META_CTRL_LEFT_ON;
    private static final String SERVER = "10.0.2.2";

    private final StringBuilder report = new StringBuilder();
    private int failed;
    private MainActivity activity;
    private PaneView leftPane, rightPane;
    private File base, left, right;

    private interface Step {
        void run() throws Exception;
    }

    private interface Check {
        boolean ok() throws Exception;
    }

    @Override public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        start();
    }

    @Override public void onStart() {
        try {
            prepare();
            Intent intent = new Intent(getTargetContext(), MainActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            activity = (MainActivity) startActivitySync(intent);
            SystemClock.sleep(3000);
            leftPane = ui(() -> activity.activePane());
            rightPane = ui(() -> activity.other(leftPane));
            runAll();
        } catch (Throwable t) {
            fail("start", t);
        }
        report.append(failed == 0 ? "ALL PASSED\n" : failed + " STEP(S) FAILED\n");
        Bundle out = new Bundle();
        out.putString("stream", "\n" + report);
        finish(Activity.RESULT_OK, out);
    }

    // ---- The steps

    private void runAll() {
        step("window and layout", () -> {
            waitFor("window focus", () -> activity.hasWindowFocus());
            String sizes = ui(() -> {
                View root = (View) field(activity, "root");
                ViewGroup bar = (ViewGroup) ((View) field(leftPane, "back")).getParent();
                return "screen " + root.getWidth() + "x" + root.getHeight() + ", panes "
                        + leftPane.getWidth() + "+" + rightPane.getWidth() + ", toolbar needs "
                        + bar.getWidth() + " of " + ((View) bar.getParent()).getWidth()
                        + ", density " + activity.getResources().getDisplayMetrics().density;
            });
            report.append("INFO ").append(sizes).append('\n');
        });
        step("open folders", () -> {
            show(leftPane, left);
            show(rightPane, right);
            check(has(leftPane, "a.txt") && has(leftPane, "Folder"), "listing is incomplete");
        });
        step("remote: press OK opens a folder, Back goes up", () -> {
            cursor(leftPane, "Folder");
            key(KeyEvent.KEYCODE_DPAD_CENTER, 0);
            waitFor("inside Folder", () -> leftPane.tab().loc.path.endsWith("/Folder"));
            loaded(leftPane);
            key(KeyEvent.KEYCODE_BACK, 0);
            waitFor("back up", () -> leftPane.tab().loc.path.equals(left.getPath()));
            loaded(leftPane);
        });
        step("remote: holding OK shows the large menu", () -> {
            cursor(leftPane, "a.txt");
            hold(KeyEvent.KEYCODE_DPAD_CENTER, 2700);
            waitFor("a dialog", () -> !activity.hasWindowFocus());
            check(findText("Move to other pane") != null, "the menu has no Move entry");
            key(KeyEvent.KEYCODE_BACK, 0);
            waitFor("dialog closed", () -> activity.hasWindowFocus());
        });
        step("mouse: right-click shows a popup menu", () -> {
            rightClick(item(leftPane, "a.txt"));
            waitFor("popup", this::popupOpen);
            check(ui(activity::hasWindowFocus), "the popup should not be a dialog");
            key(KeyEvent.KEYCODE_ESCAPE, 0);
            waitFor("popup closed", () -> !popupOpen());
            rightClick(inside(rightPane.files, 0.5f, 0.8f));
            waitFor("popup on empty space", this::popupOpen);
            key(KeyEvent.KEYCODE_ESCAPE, 0);
            waitFor("popup closed", () -> !popupOpen());
        });
        step("popup Copy, then Ctrl+V in the other pane", () -> {
            rightClick(item(leftPane, "a.txt"));
            waitFor("popup", this::popupOpen);
            click(popupRow("Copy"));
            waitFor("clipboard", () -> App.get().clipboard().size() == 1);
            click(inside(rightPane.files, 0.5f, 0.8f));
            key(KeyEvent.KEYCODE_V, CTRL);
            waitFor("pasted file", () -> new File(right, "a.txt").isFile() && has(rightPane, "a.txt"));
            check(new File(left, "a.txt").isFile(), "the original went missing");
            check(new File(right, "a.txt").delete(), "cleanup");
            show(rightPane, right);
        });
        step("checkboxes in icon view", () -> {
            clear(leftPane);
            for (String name : new String[] {"a.txt", "b.txt"}) {
                int[] box = gridBox(leftPane, name);
                hover(box);
                click(box);
                SystemClock.sleep(150);
            }
            check(selected(leftPane) == 2, "expected 2 selected, got " + selected(leftPane));
        });
        step("details view: checkboxes, select all, Ctrl-click and box", () -> {
            ui(() -> {
                leftPane.setGrid(false);
                return null;
            });
            SystemClock.sleep(500);
            int[] b = item(leftPane, "b.txt");
            int[] box = {origin(leftPane.files)[0] + dp(15), b[1]};
            click(box);
            check(selected(leftPane) == 1, "unticking b left " + selected(leftPane));
            View header = (View) field(leftPane, "header");
            int[] all = {origin(header)[0] + dp(15), center(header)[1]};
            click(all);
            check(selected(leftPane) == count(leftPane), "select all gave " + selected(leftPane));
            SystemClock.sleep(500);
            click(all);
            check(selected(leftPane) == 0, "clear all left " + selected(leftPane));
            click(item(leftPane, "a.txt"));
            SystemClock.sleep(500);
            mouseClick(item(leftPane, "c.txt"), MotionEvent.BUTTON_PRIMARY, CTRL);
            check(selected(leftPane) == 2, "Ctrl-click gave " + selected(leftPane));
            clear(leftPane);
            int[] from = inside(leftPane.files, 0.6f, 0.9f);
            drag(from, item(leftPane, "a.txt"), 0);
            check(selected(leftPane) >= 2, "box selected " + selected(leftPane));
            clear(leftPane);
        });
        step("mouse drag moves two files", () -> {
            tick("a.txt");
            tick("b.txt");
            drag(item(leftPane, "a.txt"), inside(rightPane.files, 0.5f, 0.5f), 0);
            waitFor("moved", () -> new File(right, "a.txt").isFile() && new File(right, "b.txt").isFile()
                    && !new File(left, "a.txt").exists() && !new File(left, "b.txt").exists());
            check(!popupOpen() && ui(activity::hasWindowFocus), "dropping should not ask anything");
        });
        step("Ctrl+Z undoes the move", () -> {
            SystemClock.sleep(800);
            key(KeyEvent.KEYCODE_Z, CTRL);
            waitFor("moved back", () -> new File(left, "a.txt").isFile() && new File(left, "b.txt").isFile()
                    && !new File(right, "a.txt").exists());
            settle();
        });
        step("the drag picture says what letting go will do", () -> {
            clear(leftPane);
            DragView ghost = (DragView) field(activity, "ghost");
            int[] from = item(leftPane, "pic.png");
            int[] to = inside(rightPane.files, 0.5f, 0.8f);
            SystemClock.sleep(500);
            long down = SystemClock.uptimeMillis();
            mouse(down, MotionEvent.ACTION_DOWN, from[0], from[1], MotionEvent.BUTTON_PRIMARY, 0);
            glide(down, from, to);
            check(ui(() -> ghost.isShown()), "no drag picture");
            String note = ui(ghost::note);
            check(note.equals("Move to right"), "the note says: " + note);
            inject(keyEvent(down, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_CTRL_LEFT, CTRL));
            SystemClock.sleep(300);
            note = ui(ghost::note);
            check(note.equals("Copy to right"), "with Ctrl the note says: " + note);
            inject(keyEvent(down, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_CTRL_LEFT, 0));
            glide(down, to, from);
            check(ui(ghost::effect) == DragView.Effect.NONE, "at home: " + ui(ghost::effect));
            int[] nowhere = center((View) field(leftPane, "up"));
            glide(down, from, nowhere);
            check(ui(ghost::effect) == DragView.Effect.BLOCKED, "over a button: " + ui(ghost::effect));
            key(KeyEvent.KEYCODE_ESCAPE, 0);
            check(!ui(() -> ghost.isShown()), "Escape left the picture");
            mouse(down, MotionEvent.ACTION_UP, nowhere[0], nowhere[1], 0, 0);
            SystemClock.sleep(500);
            check(new File(left, "pic.png").isFile() && !new File(right, "pic.png").exists(),
                    "a cancelled drag moved the file");
        });
        step("Ctrl+drag copies", () -> {
            clear(leftPane);
            drag(item(leftPane, "c.txt"), inside(rightPane.files, 0.5f, 0.5f), CTRL);
            waitFor("copied", () -> new File(right, "c.txt").isFile() && new File(left, "c.txt").isFile());
            settle();
        });
        step("drag onto a folder", () -> {
            clear(leftPane);
            drag(item(leftPane, "b.txt"), item(leftPane, "Folder"), 0);
            waitFor("inside the folder", () -> new File(left, "Folder/b.txt").isFile());
            SystemClock.sleep(800);
            key(KeyEvent.KEYCODE_Z, CTRL);
            waitFor("undone", () -> new File(left, "b.txt").isFile());
            settle();
        });
        step("drag onto the trash button, open the trash, drag back out", () -> {
            clear(rightPane);
            drag(item(rightPane, "c.txt"), center((View) field(leftPane, "trash")), 0);
            waitFor("gone to trash", () -> !new File(right, "c.txt").exists());
            settle();
            click(center((View) field(leftPane, "trash")));
            waitFor("trash open", () -> Virtual.isTrash(leftPane.tab().loc));
            loaded(leftPane);
            waitFor("file listed in trash", () -> has(leftPane, "c.txt"));
            drag(item(leftPane, "c.txt"), inside(rightPane.files, 0.5f, 0.5f), 0);
            waitFor("dragged out", () -> new File(right, "c.txt").isFile());
            settle();
            show(leftPane, left);
        });
        step("Delete key moves to trash and undo restores", () -> {
            clear(leftPane);
            click(item(leftPane, "c.txt"));
            key(KeyEvent.KEYCODE_FORWARD_DEL, 0);
            waitFor("trashed", () -> !new File(left, "c.txt").exists());
            SystemClock.sleep(800);
            key(KeyEvent.KEYCODE_Z, CTRL);
            waitFor("restored", () -> new File(left, "c.txt").isFile());
            settle();
        });
        step("toolbar buttons switch between icon and details view", () -> {
            View details = (View) field(leftPane, "detailsView");
            View icons = (View) field(leftPane, "iconsView");
            click(center(icons));
            check(ui(() -> leftPane.tab().grid && icons.isActivated() && !details.isActivated()), "not icons");
            click(center(details));
            check(ui(() -> !leftPane.tab().grid && details.isActivated() && !icons.isActivated()),
                    "not details");
            click(center(icons));
            check(ui(() -> leftPane.tab().grid), "not back to icons");
        });
        step("Delete button trashes the selection, and asks when nothing is selected", () -> {
            View delete = (View) field(leftPane, "delete");
            clear(leftPane);
            click(item(leftPane, "c.txt"));
            SystemClock.sleep(500);
            click(center(delete));
            waitFor("trashed", () -> !new File(left, "c.txt").exists());
            SystemClock.sleep(800);
            key(KeyEvent.KEYCODE_Z, CTRL);
            waitFor("restored", () -> new File(left, "c.txt").isFile());
            settle();
            cursor(leftPane, "c.txt");
            click(center(delete));
            waitFor("a question", () -> !activity.hasWindowFocus());
            key(KeyEvent.KEYCODE_BACK, 0);
            waitFor("closed", () -> activity.hasWindowFocus());
            check(new File(left, "c.txt").isFile(), "deleted without an answer");
        });
        step("properties box with checksums", () -> {
            clear(leftPane);
            click(item(leftPane, "a.txt"));
            key(KeyEvent.KEYCODE_ENTER, KeyEvent.META_ALT_ON | KeyEvent.META_ALT_LEFT_ON);
            waitFor("box", () -> !activity.hasWindowFocus());
            waitForText("a.txt Properties", "Type of file:", "1 byte");
            pressText("Checksums");
            waitForText("0cc175b9c0f1b6a831c399e269772661");
            pressText("OK");
            waitFor("closed", () -> activity.hasWindowFocus());
            cursor(leftPane, "Folder");
            key(KeyEvent.KEYCODE_ENTER, KeyEvent.META_ALT_ON | KeyEvent.META_ALT_LEFT_ON);
            waitForText("Contains:", "0 folders");
            key(KeyEvent.KEYCODE_BACK, 0);
            waitFor("closed", () -> activity.hasWindowFocus());
        });
        step("New folder button names it in place", () -> {
            click(center((View) field(leftPane, "newFolder")));
            waitFor("name box", () -> leftPane.renaming());
            type(leftPane, "Made");
            waitFor("folder renamed", () -> new File(left, "Made").isDirectory());
            settle();
        });
        step("F2 renames and undo reverts", () -> {
            clear(leftPane);
            click(item(leftPane, "a.txt"));
            key(KeyEvent.KEYCODE_F2, 0);
            waitFor("name box", () -> leftPane.renaming());
            type(leftPane, "renamed.txt");
            waitFor("renamed", () -> new File(left, "renamed.txt").isFile());
            SystemClock.sleep(800);
            key(KeyEvent.KEYCODE_Z, CTRL);
            waitFor("reverted", () -> new File(left, "a.txt").isFile());
            settle();
        });
        step("tabs with Ctrl+T and Ctrl+W", () -> {
            click(inside(leftPane.files, 0.9f, 0.9f));
            key(KeyEvent.KEYCODE_T, CTRL);
            waitFor("second tab", () -> leftPane.tabCount() == 2);
            loaded(leftPane);
            key(KeyEvent.KEYCODE_W, CTRL);
            waitFor("one tab", () -> leftPane.tabCount() == 1);
            settle();
        });
        step("remote: Play/Pause selects several, Back clears", () -> {
            cursor(leftPane, "a.txt");
            key(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, 0);
            key(KeyEvent.KEYCODE_DPAD_DOWN, 0);
            key(KeyEvent.KEYCODE_DPAD_CENTER, 0);
            check(selected(leftPane) == 2, "expected 2 selected, got " + selected(leftPane));
            key(KeyEvent.KEYCODE_BACK, 0);
            check(selected(leftPane) == 0, "Back left " + selected(leftPane));
        });
        step("drag onto a tab", () -> {
            ui(() -> {
                rightPane.newTab(new Loc("local", new File(left, "Folder").getPath()));
                rightPane.select(0);
                return null;
            });
            loaded(rightPane);
            clear(leftPane);
            View tabs = (View) field(rightPane, "tabRow");
            int[] second = center(ui(() -> ((ViewGroup) tabs).getChildAt(1)));
            drag(item(leftPane, "c.txt"), second, 0);
            waitFor("moved into the tab's folder", () -> new File(left, "Folder/c.txt").isFile());
            SystemClock.sleep(800);
            key(KeyEvent.KEYCODE_Z, CTRL);
            waitFor("undone", () -> new File(left, "c.txt").isFile());
            settle();
            ui(() -> {
                rightPane.close(1);
                return null;
            });
        });
        step("unzip", () -> extract("archive.zip", "archive/dir/deep.txt", null));
        step("unpack a password-protected 7z", () -> {
            if (new File(base, "secret.7z").isFile()) extract("secret.7z", "secret/inside.txt", "secret");
        });
        step("search", () -> {
            ui(() -> {
                rightPane.navigate(Virtual.search(new Loc("local", right.getPath()), "deep"), null);
                return null;
            });
            loaded(rightPane);
            waitFor("a result", () -> has(rightPane, "deep.txt"));
            show(rightPane, right);
        });
        step("picture viewer", () -> {
            cursor(leftPane, "pic.png");
            key(KeyEvent.KEYCODE_DPAD_CENTER, 0);
            waitFor("viewer", () -> !activity.hasWindowFocus());
            SystemClock.sleep(1000);
            key(KeyEvent.KEYCODE_BACK, 0);
            waitFor("viewer closed", () -> activity.hasWindowFocus());
        });
        step("settings and help dialogs", () -> {
            ui(() -> {
                activity.actions().settingsMenu();
                return null;
            });
            waitFor("settings", () -> !activity.hasWindowFocus());
            key(KeyEvent.KEYCODE_BACK, 0);
            waitFor("closed", () -> activity.hasWindowFocus());
            ui(() -> {
                activity.actions().help();
                return null;
            });
            waitFor("help", () -> !activity.hasWindowFocus());
            key(KeyEvent.KEYCODE_BACK, 0);
            waitFor("closed", () -> activity.hasWindowFocus());
        });
        step("LocalSend screen pages", () -> {
            ui(() -> {
                activity.showLocalSend(new ArrayList<>());
                return null;
            });
            SystemClock.sleep(1000);
            View screen = (View) field(activity, "localSend");
            View[] tabs = (View[]) field(screen, "tabs");
            for (View tab : tabs) {
                click(center(tab));
                SystemClock.sleep(800);
            }
            key(KeyEvent.KEYCODE_BACK, 0);
            waitFor("closed", () -> screen.getVisibility() != View.VISIBLE);
        });
        step("LocalSend: send to itself with Quick Save", () -> {
            File received = new File(base, "received");
            App.get().settings().setReceiveFolder(new Loc("local", received.getPath()));
            App.get().settings().setQuickSave(Settings.QuickSave.EVERYONE);
            Device self = App.get().share().find("127.0.0.1");
            ui(() -> {
                activity.actions().send(self, Collections.singletonList(
                        new Loc("local", new File(left, "a.txt").getPath())));
                return null;
            });
            waitFor("received file", 30000, () -> new File(received, "a.txt").isFile());
            settle();
        });
        step("LocalSend: incoming offer asks first", () -> {
            File received = new File(base, "received");
            App.get().settings().setQuickSave(Settings.QuickSave.OFF);
            Device self = App.get().share().find("127.0.0.1");
            ui(() -> {
                activity.actions().send(self, Collections.singletonList(
                        new Loc("local", new File(left, "b.txt").getPath())));
                return null;
            });
            waitFor("question", 30000, () -> findText("Accept") != null);
            pressText("Accept");
            waitFor("received file", 30000, () -> new File(received, "b.txt").isFile());
            settle();
            ui(() -> {
                activity.showLocalSend(new ArrayList<>());
                return null;
            });
            View screen = (View) field(activity, "localSend");
            click(center(((View[]) field(screen, "tabs"))[2]));
            SystemClock.sleep(800);
            key(KeyEvent.KEYCODE_BACK, 0);
        });
        step("compare mode marks, selects, copies and moves together", this::compare);
        step("app icons in the sidebar open apps", () -> {
            ui(() -> {
                Apps.choose(activity);
                return null;
            });
            waitForText("Apps to show");
            key(KeyEvent.KEYCODE_BACK, 0);
            waitFor("closed", () -> activity.hasWindowFocus());
            ui(() -> {
                App.get().settings().setApps(Collections.singletonList("com.android.settings"));
                activity.appsChanged();
                return null;
            });
            SystemClock.sleep(800);
            ViewGroup sidebar = (ViewGroup) field(activity, "sidebar");
            View icon = ui(() -> picture(sidebar, "Settings"));
            check(icon != null, "no icon for Settings");
            click(center(icon));
            waitFor("the app", () -> !activity.hasWindowFocus());
            SystemClock.sleep(1500);
            key(KeyEvent.KEYCODE_BACK, 0);
            waitFor("back again", () -> activity.hasWindowFocus());
        });
        step("network computer search dialog", () -> {
            ui(() -> {
                NetworkUi.find(activity);
                return null;
            });
            waitFor("dialog", () -> !activity.hasWindowFocus());
            SystemClock.sleep(4000);
            key(KeyEvent.KEYCODE_BACK, 0);
            waitFor("closed", () -> activity.hasWindowFocus());
        });
        step("list a computer's shared folders", () -> {
            List<String> shares = ShareList.of(SERVER, 445, "tv", "secret", "");
            check(shares.contains("media"), "got " + shares);
        });
        step("browse and copy on a network share", () -> {
            Settings.Share share = new Settings.Share();
            share.id = "smb-smoke";
            share.host = SERVER;
            share.share = "media";
            share.user = "tv";
            share.password = "secret";
            ui(() -> {
                App.get().settings().setShares(new ArrayList<>(Collections.singletonList(share)));
                activity.applySettings();
                rightPane.navigate(new Loc(share.id, "/"), null);
                return null;
            });
            loaded(rightPane);
            check(rightPane.tab().error == null, String.valueOf(rightPane.tab().error));
            ui(() -> {
                activity.actions().transfer(Collections.singletonList(
                        new Loc("local", new File(left, "b.txt").getPath())), rightPane.tab().loc, false);
                return null;
            });
            waitFor("file on the share", 30000, () -> has(rightPane, "b.txt"));
            settle();
            clear(rightPane);
            drag(item(rightPane, "b.txt"), item(leftPane, "Folder"), 0);
            waitFor("moved off the share", 30000, () -> new File(left, "Folder/b.txt").isFile()
                    && !has(rightPane, "b.txt"));
            settle();
        });
        step("a wrong password is explained", () -> {
            try {
                ShareList.of(SERVER, 445, "tv", "wrong", "");
                throw new AssertionError("the wrong password was accepted");
            } catch (IOException expected) {
                check(String.valueOf(expected.getMessage()).contains("password wasn't accepted"),
                        "it says: " + expected.getMessage());
            }
        });
        step("a saved computer goes straight to its folders, one press opens", () -> {
            Method connect = NetworkUi.class.getDeclaredMethod("connect", MainActivity.class, String.class,
                    String.class);
            connect.setAccessible(true);
            ui(() -> {
                activity.activePane().navigate(App.get().places().home(), null);
                return connect.invoke(null, activity, SERVER, "");
            });
            waitForText("Open a shared folder", "media");
            SystemClock.sleep(500);
            pressItem("media");
            waitFor("share open", 30000, () -> activity.hasWindowFocus()
                    && !activity.activePane().tab().loc.fs.equals("local"));
            loaded(activity.activePane());
            check(activity.activePane().tab().error == null, String.valueOf(activity.activePane().tab().error));
        });
        step("tabs only view: one pane, drag onto tabs, and back", this::tabsOnly);
        step("Share to PC: sign in, upload, extract, delete and stop", this::shareToPc);
        step("Quit closes the app, and it opens again", () -> {
            Activity old = activity;
            ui(() -> {
                activity.quit();
                return null;
            });
            waitFor("closed", () -> old.isDestroyed());
            Intent intent = new Intent(getTargetContext(), MainActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            activity = (MainActivity) startActivitySync(intent);
            SystemClock.sleep(2000);
            leftPane = ui(() -> activity.activePane());
            rightPane = ui(() -> activity.other(leftPane));
            waitFor("window focus", () -> activity.hasWindowFocus());
        });
    }

    private void compare() throws Exception {
        File a = new File(base, "cmpL");
        File b = new File(base, "cmpR");
        long old = System.currentTimeMillis() - 100_000_000L;
        stamped(new File(a, "same.txt"), "same", old);
        stamped(new File(b, "same.txt"), "same", old);
        stamped(new File(a, "mine.txt"), "mine", old);
        stamped(new File(a, "newer.txt"), "new text", old + 50_000_000L);
        stamped(new File(b, "newer.txt"), "old", old);
        stamped(new File(b, "theirs.txt"), "theirs", old);
        stamped(new File(a, "sub/x"), "1", old);
        stamped(new File(b, "sub/y"), "2", old);
        // The panes are found again by position, left pane first.
        show(leftPane, a);
        show(rightPane, b);
        PaneView first = ui(() -> origin2(leftPane) < origin2(rightPane) ? leftPane : rightPane);
        PaneView second = ui(() -> activity.other(first));
        show(first, a);
        show(second, b);
        clear(first);
        click(inside(first.files, 0.9f, 0.9f));
        key(KeyEvent.KEYCODE_E, CTRL);
        waitFor("marks", () -> mark(first, "sub") == Compare.State.FOLDER_DIFFERS);
        check(ui(() -> mark(first, "same.txt") == Compare.State.SAME
                && mark(first, "mine.txt") == Compare.State.ONLY_HERE
                && mark(first, "newer.txt") == Compare.State.NEWER
                && mark(second, "newer.txt") == Compare.State.OLDER
                && mark(second, "theirs.txt") == Compare.State.ONLY_HERE), "wrong marks");
        click(center((View) field(activity.compare(), "selectLeft")));
        check(selected(first) == 2, "expected 2 to copy, got " + selected(first));
        drag(item(first, "mine.txt"), inside(second.files, 0.5f, 0.85f), CTRL);
        waitForText("already exists");
        SystemClock.sleep(500);
        pressItem("Replace");
        waitFor("copied", () -> new File(b, "mine.txt").isFile() && new File(b, "newer.txt").length() == 8);
        settle();
        waitFor("marked the same after copying", () -> mark(first, "mine.txt") == Compare.State.SAME
                && mark(first, "newer.txt") == Compare.State.SAME);
        clear(first);
        click(center((View) field(activity.compare(), "onlyButton")));
        check(ui(() -> !has(first, "same.txt") && has(first, "sub") && has(second, "theirs.txt")),
                "differences only is wrong");
        cursor(first, "sub");
        key(KeyEvent.KEYCODE_DPAD_CENTER, 0);
        waitFor("both inside sub", () -> first.tab().loc.path.endsWith("cmpL/sub")
                && second.tab().loc.path.endsWith("cmpR/sub"));
        loaded(first);
        loaded(second);
        key(KeyEvent.KEYCODE_BACK, 0);
        waitFor("both back up", () -> first.tab().loc.path.endsWith("cmpL")
                && second.tab().loc.path.endsWith("cmpR"));
        loaded(first);
        loaded(second);
        key(KeyEvent.KEYCODE_E, CTRL);
        waitFor("compare off", () -> !activity.compare().on() && has(first, "same.txt"));
        show(leftPane, left);
        show(rightPane, right);
    }

    private void tabsOnly() throws Exception {
        PaneView first = ui(() -> origin2(leftPane) < origin2(rightPane) ? leftPane : rightPane);
        PaneView second = ui(() -> activity.other(first));
        // Folders of this step's own, so earlier steps can't change what is in them.
        File here = new File(base, "tabs-here");
        File there = new File(base, "tabs-there");
        check(new File(here, "Folder").mkdirs() && there.mkdirs(), "setup");
        write(new File(here, "a.txt"), "a");
        write(new File(here, "c.txt"), "c");
        show(first, here);
        show(second, there);
        int mine = ui(first::tabCount);
        int theirs = ui(second::tabCount);
        int narrow = ui(first::getWidth);
        click(inside(first.files, 0.9f, 0.9f));
        click(center((View) field(first, "layoutButton")));
        waitFor("one pane", () -> activity.single() && !second.isShown() && first.getWidth() > narrow * 3 / 2);
        check(ui(first::tabCount) == mine + theirs, "tabs were lost");
        loaded(first);
        check(ui(() -> first.tab().loc.path.equals(here.getPath())), "a different tab is showing");

        // Letting go on a tab moves the files into its folder.
        int home = ui(first::currentTab);
        drag(item(first, "c.txt"), tabChip(first, there), 0);
        waitFor("moved onto the tab", () -> new File(there, "c.txt").isFile() && !new File(here, "c.txt").exists());
        check(ui(() -> first.currentTab() == home), "a quick drop should not switch tabs");
        settle();
        key(KeyEvent.KEYCODE_Z, CTRL);
        waitFor("undone", () -> new File(here, "c.txt").isFile());
        settle();

        // Resting on a tab opens it, and the files can be dropped inside.
        int[] from = item(first, "c.txt");
        int[] chip = tabChip(first, there);
        SystemClock.sleep(500);
        long down = SystemClock.uptimeMillis();
        mouse(down, MotionEvent.ACTION_DOWN, from[0], from[1], MotionEvent.BUTTON_PRIMARY, 0);
        glide(down, from, chip);
        waitFor("the tab to open", () -> first.tab().loc.path.equals(there.getPath()) && !first.tab().loading);
        SystemClock.sleep(500);
        int[] below = inside(first.files, 0.6f, 0.85f);
        glide(down, chip, below);
        mouse(down, MotionEvent.ACTION_UP, below[0], below[1], 0, 0);
        waitFor("dropped in the opened tab", () -> new File(there, "c.txt").isFile());
        settle();
        key(KeyEvent.KEYCODE_Z, CTRL);
        waitFor("undone again", () -> new File(here, "c.txt").isFile());
        settle();
        ui(() -> {
            first.select(home);
            return null;
        });
        loaded(first);

        // A folder dropped on + opens in a new tab.
        clear(first);
        int before = ui(first::tabCount);
        View row = (View) field(first, "tabRow");
        View add = ui(() -> ((ViewGroup) row).getChildAt(before));
        drag(item(first, "Folder"), center(add), 0);
        waitFor("new tab", () -> first.tabCount() == before + 1 && first.tab().loc.path.endsWith("/Folder"));
        check(new File(here, "Folder").isDirectory(), "the folder moved");
        ui(() -> {
            first.close(first.currentTab());
            first.select(home);
            return null;
        });
        loaded(first);

        int tab = ui(first::currentTab);
        key(KeyEvent.KEYCODE_TAB, 0);
        waitFor("the next tab", () -> first.currentTab() != tab);
        ui(() -> {
            first.select(home);
            return null;
        });
        loaded(first);

        cursor(first, "a.txt");
        hold(KeyEvent.KEYCODE_DPAD_CENTER, 2700);
        waitFor("a dialog", () -> !activity.hasWindowFocus());
        check(findText("Copy to tab") != null, "the menu has no Copy to tab");
        check(findText("other pane") == null, "the menu still offers the other pane");
        pressItem("Copy to tab");
        waitForText("tabs-there");
        pressItem("tabs-there");
        waitFor("copied to the tab", () -> new File(there, "a.txt").isFile());
        settle();
        check(new File(there, "a.txt").delete(), "cleanup");

        // Comparing borrows a second pane.
        key(KeyEvent.KEYCODE_E, CTRL);
        waitFor("two panes to compare", () -> activity.compare().on() && !activity.single() && second.isShown());
        loaded(first);
        loaded(second);
        key(KeyEvent.KEYCODE_E, CTRL);
        waitFor("one pane again", () -> !activity.compare().on() && activity.single() && !second.isShown());
        check(ui(first::tabCount) == mine + theirs, "comparing lost tabs");

        key(KeyEvent.KEYCODE_D, CTRL);
        waitFor("two panes", () -> !activity.single() && second.isShown());
        check(ui(() -> first.tabCount() == mine && second.tabCount() == theirs),
                "tabs went to the wrong sides: " + first.tabCount() + " and " + second.tabCount());
        show(leftPane, left);
        show(rightPane, right);
    }

    /** Where the tab showing a folder is on the screen. */
    private int[] tabChip(PaneView pane, File folder) throws Exception {
        View row = (View) field(pane, "tabRow");
        View chip = ui(() -> {
            for (int i = 0; i < pane.tabCount(); i++) {
                if (i != pane.currentTab() && pane.tabLoc(i).path.equals(folder.getPath())) {
                    return ((ViewGroup) row).getChildAt(i);
                }
            }
            return null;
        });
        check(chip != null, "no tab for " + folder.getName());
        return center(chip);
    }

    private void shareToPc() throws Exception {
        File pc = new File(base, "pc");
        check(pc.mkdirs(), "setup");
        try (ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(new File(pc, "sent.zip")))) {
            for (String name : new String[] {"top.txt", "dir/deep.txt"}) {
                zip.putNextEntry(new ZipEntry(name));
                zip.write(name.getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        File locked = new File(base, "secret.7z");
        if (locked.isFile()) {
            java.nio.file.Files.copy(locked.toPath(), new File(pc, "locked.7z").toPath());
        }
        show(leftPane, pc);
        ui(() -> {
            ShareScreen.open(activity);
            return null;
        });
        waitForText("Turn on");
        pressText("Turn on");
        waitFor("sharing", () -> App.get().web().on());
        waitForText("Then enter this PIN");
        WebServer server = App.get().web().server();
        int port = server.port();

        check(web(port, "GET", "/", null, null).contains("<title>TV Files</title>"), "no page");
        check(web(port, "GET", "/app.js", null, null).contains("use strict"), "no script");
        check(web(port, "GET", "/api/roots", null, null).startsWith("HTTP/1.1 401"), "open to anyone");
        String reply = web(port, "POST", "/api/login", null, "{\"pin\":\"" + server.pin() + "\"}");
        int at = reply.indexOf("tvfiles=");
        check(at > 0, "sign-in failed: " + reply);
        String cookie = reply.substring(at, reply.indexOf(';', at));
        reply = web(port, "GET", "/api/roots", cookie, null);
        check(reply.contains("/storage/emulated/0"), "no storage listed: " + reply);

        reply = web(port, "PUT", "/api/upload?dir=" + encode(pc) + "&name=web%2Fup.txt&conflict=keep",
                cookie, "from the browser");
        check(new File(pc, "web/up.txt").length() == 16, "upload failed: " + reply);
        waitFor("the TV to show it", () -> has(leftPane, "web"));

        webJob(port, cookie, "/api/extract",
                "{\"path\":\"" + pc.getPath() + "/sent.zip\",\"newFolder\":true}");
        check(new File(pc, "sent/dir/deep.txt").isFile(), "not extracted");
        if (locked.isFile()) {
            String path = "{\"path\":\"" + pc.getPath() + "/locked.7z\",\"newFolder\":true";
            String state = webJob(port, cookie, "/api/extract", path + "}");
            check(state.contains("\"needsPassword\":true"), "no password question: " + state);
            check(!new File(pc, "locked").exists(), "an empty folder was left behind");
            state = webJob(port, cookie, "/api/extract", path + ",\"password\":\"wrong\"}");
            check(state.contains("\"needsPassword\":true"), "a wrong password was taken: " + state);
            state = webJob(port, cookie, "/api/extract", path + ",\"password\":\"secret\"}");
            check(new File(pc, "locked/inside.txt").isFile(), "7z not extracted: " + state);
        }
        webJob(port, cookie, "/api/delete", "{\"paths\":[\"" + pc.getPath() + "/web\"]}");
        check(!new File(pc, "web").exists(), "not deleted");
        settle();

        pressText("Stop sharing");
        waitFor("sharing off", () -> !App.get().web().on() && activity.hasWindowFocus());
        try {
            web(port, "GET", "/", null, null);
            throw new AssertionError("still answering after sharing stopped");
        } catch (IOException expected) {
            // Nothing is listening.
        }
        show(leftPane, left);
    }

    private static String encode(File file) throws IOException {
        return URLEncoder.encode(file.getPath(), "UTF-8");
    }

    /** Starts work through the page's interface and returns its final state. */
    private static String webJob(int port, String cookie, String path, String json) throws Exception {
        String reply = web(port, "POST", path, cookie, json);
        int at = reply.indexOf("\"task\":\"");
        check(at > 0, "no task: " + reply);
        String id = reply.substring(at + 8, reply.indexOf('"', at + 8));
        for (int i = 0; i < 100; i++) {
            String state = web(port, "GET", "/api/task?id=" + id, cookie, null);
            if (state.contains("\"finished\":true")) return state;
            SystemClock.sleep(200);
        }
        throw new AssertionError("the work never finished");
    }

    /** One request, as a browser would send it; the reply includes its headers. */
    private static String web(int port, String method, String target, String cookie, String body)
            throws IOException {
        try (Socket socket = new Socket("127.0.0.1", port)) {
            socket.setSoTimeout(20000);
            byte[] data = body == null ? new byte[0] : body.getBytes(StandardCharsets.UTF_8);
            String head = method + " " + target + " HTTP/1.1\r\nHost: 127.0.0.1:" + port + "\r\n"
                    + "X-TVFiles: 1\r\nContent-Length: " + data.length + "\r\n"
                    + (cookie == null ? "" : "Cookie: " + cookie + "\r\n") + "\r\n";
            socket.getOutputStream().write(head.getBytes(StandardCharsets.US_ASCII));
            socket.getOutputStream().write(data);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int n;
            while ((n = socket.getInputStream().read(buffer)) != -1) out.write(buffer, 0, n);
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static int origin2(View view) {
        int[] at = new int[2];
        view.getLocationOnScreen(at);
        return at[0];
    }

    private Compare.State mark(PaneView pane, String name) {
        int i = index(pane, name);
        return i < 0 ? null : activity.compare().state(pane, pane.tab().selection.items().get(i));
    }

    private static void stamped(File file, String text, long time) throws IOException {
        file.getParentFile().mkdirs();
        write(file, text);
        check(file.setLastModified(time), "this storage doesn't keep dates");
    }

    private static View picture(ViewGroup in, String label) {
        for (int i = 0; i < in.getChildCount(); i++) {
            View child = in.getChildAt(i);
            if (child instanceof ImageView && label.contentEquals(String.valueOf(child.getContentDescription()))) {
                return child;
            }
            if (child instanceof ViewGroup) {
                View found = picture((ViewGroup) child, label);
                if (found != null) return found;
            }
        }
        return null;
    }

    private void extract(String archive, String expected, String password) throws Exception {
        if (new File(base, archive).isFile()) {
            File from = new File(base, archive);
            check(from.renameTo(new File(left, archive)), "couldn't place the archive");
            show(leftPane, left);
        }
        show(rightPane, right);
        Method method = Actions.class.getDeclaredMethod("extract", List.class, Loc.class, boolean.class);
        method.setAccessible(true);
        Loc item = new Loc("local", new File(left, archive).getPath());
        ui(() -> method.invoke(activity.actions(), Collections.singletonList(item),
                new Loc("local", right.getPath()), true));
        if (password != null) {
            waitFor("password question", 20000, () -> findText("Password for") != null);
            SystemClock.sleep(500);
            sendStringSync(password);
            pressText("Extract");
        }
        waitFor("extracted " + expected, 20000, () -> new File(right, expected).isFile());
        settle();
    }

    // ---- Support

    private void prepare() throws IOException {
        File storage = Environment.getExternalStorageDirectory();
        base = new File(storage, "SmokeTest");
        left = new File(base, "left");
        right = new File(base, "right");
        check(left.isDirectory() || left.mkdirs(), "no storage access");
        check(right.isDirectory() || right.mkdirs(), "no storage access");
        new File(left, "Folder").mkdir();
        write(new File(left, "a.txt"), "a");
        write(new File(left, "b.txt"), "bb");
        write(new File(left, "c.txt"), "ccc");
        try (ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(new File(left, "archive.zip")))) {
            for (String name : new String[] {"inside.txt", "dir/deep.txt"}) {
                zip.putNextEntry(new ZipEntry(name));
                zip.write(name.getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        Bitmap picture = Bitmap.createBitmap(320, 200, Bitmap.Config.ARGB_8888);
        picture.eraseColor(0xFF3366CC);
        try (FileOutputStream out = new FileOutputStream(new File(left, "pic.png"))) {
            picture.compress(Bitmap.CompressFormat.PNG, 100, out);
        }
        // An encrypted archive can't be made here, so the workflow supplies one.
        File supplied = new File(storage, "Download/smoke-secret.7z");
        if (supplied.canRead()) {
            try (FileOutputStream out = new FileOutputStream(new File(base, "secret.7z"))) {
                java.nio.file.Files.copy(supplied.toPath(), out);
            }
        } else {
            report.append("INFO no 7z archive supplied\n");
        }
    }

    private static void write(File file, String text) throws IOException {
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
        }
    }

    private void step(String name, Step step) {
        Log.i(TAG, "step: " + name);
        try {
            step.run();
            report.append("PASS ").append(name).append('\n');
        } catch (Throwable t) {
            fail(name, t);
        }
        try {
            recover();
        } catch (Throwable t) {
            Log.w(TAG, "recover", t);
        }
    }

    private void fail(String name, Throwable t) {
        failed++;
        while (t.getCause() != null) t = t.getCause();
        Log.w(TAG, name, t);
        StringBuilder where = new StringBuilder();
        int shown = 0;
        for (StackTraceElement e : t.getStackTrace()) {
            if (e.getClassName().startsWith("app.tvfiles") && shown++ < 4) {
                where.append(" @").append(e.getFileName()).append(':').append(e.getLineNumber());
            }
        }
        report.append("FAIL ").append(name).append(": ").append(t).append(where).append('\n');
    }

    /** Closes whatever a failed step left open. */
    private void recover() throws Exception {
        if (activity == null) return;
        for (int i = 0; i < 4; i++) {
            if (popupOpen()) {
                key(KeyEvent.KEYCODE_ESCAPE, 0);
            } else if (!ui(activity::hasWindowFocus)) {
                key(KeyEvent.KEYCODE_BACK, 0);
            } else if (((View) field(activity, "localSend")).getVisibility() == View.VISIBLE) {
                ui(() -> {
                    activity.hideLocalSend();
                    return null;
                });
            } else {
                break;
            }
            SystemClock.sleep(600);
        }
        ui(() -> {
            if (activity.single()) activity.setSingle(false);
            App.get().web().stop();
            activity.sharingChanged();
            return null;
        });
        if (leftPane.renaming()) {
            ui(() -> {
                leftPane.endRename(false);
                return null;
            });
        }
        // One failed step shouldn't leave the next looking at the wrong list.
        if (left != null && Virtual.isVirtual(leftPane.tab().loc)) show(leftPane, left);
        if (right != null && Virtual.isVirtual(rightPane.tab().loc)) show(rightPane, right);
        SystemClock.sleep(300);
    }

    private <T> T ui(Callable<T> work) throws Exception {
        FutureTask<T> task = new FutureTask<>(work);
        runOnMainSync(task);
        return task.get();
    }

    private static void check(boolean ok, String why) {
        if (!ok) throw new AssertionError(why);
    }

    private void waitFor(String what, Check check) throws Exception {
        waitFor(what, 10000, check);
    }

    private void waitFor(String what, long millis, Check check) throws Exception {
        long end = SystemClock.uptimeMillis() + millis;
        while (!ui(check::ok)) {
            if (SystemClock.uptimeMillis() > end) throw new AssertionError("Timed out waiting for " + what);
            SystemClock.sleep(150);
        }
    }

    /** Waits for background jobs and the reload that follows them. */
    private void settle() throws Exception {
        waitFor("jobs to finish", 30000, () -> App.get().jobs().active().isEmpty());
        SystemClock.sleep(900);
        loaded(leftPane);
        loaded(rightPane);
    }

    private void loaded(PaneView pane) throws Exception {
        waitFor("folder to load", 20000, () -> !pane.tab().loading);
        SystemClock.sleep(300);
    }

    private void show(PaneView pane, File folder) throws Exception {
        ui(() -> {
            pane.navigate(new Loc("local", folder.getPath()), null);
            pane.reload();
            return null;
        });
        loaded(pane);
    }

    private static boolean has(PaneView pane, String name) {
        return index(pane, name) >= 0;
    }

    /** Where an item is listed, going by the name shown. */
    private static int index(PaneView pane, String name) {
        List<Entry> items = pane.tab().selection.items();
        for (int i = 0; i < items.size(); i++) if (items.get(i).title().equals(name)) return i;
        return -1;
    }

    private int selected(PaneView pane) throws Exception {
        SystemClock.sleep(200);
        return ui(() -> pane.tab().selection.count());
    }

    private int count(PaneView pane) throws Exception {
        return ui(() -> pane.tab().selection.items().size());
    }

    private void clear(PaneView pane) throws Exception {
        ui(() -> {
            pane.tab().selection.clear();
            pane.updateStatus();
            pane.files.invalidate();
            return null;
        });
        SystemClock.sleep(500);
    }

    private void cursor(PaneView pane, String name) throws Exception {
        ui(() -> {
            pane.files.requestFocus();
            pane.tab().selection.clear();
            check(has(pane, name), name + " is not listed");
            pane.tab().selection.focus(name);
            pane.files.refresh(true);
            return null;
        });
        SystemClock.sleep(300);
    }

    private void tick(String name) throws Exception {
        int[] at = item(leftPane, name);
        click(new int[] {origin(leftPane.files)[0] + dp(15), at[1]});
        SystemClock.sleep(200);
    }

    private int dp(float v) { return Ui.dp(activity, v); }

    private int[] origin(View view) throws Exception {
        return ui(() -> {
            int[] at = new int[2];
            view.getLocationOnScreen(at);
            return at;
        });
    }

    private int[] inside(View view, float x, float y) throws Exception {
        return ui(() -> {
            int[] at = new int[2];
            view.getLocationOnScreen(at);
            at[0] += Math.round(view.getWidth() * x);
            at[1] += Math.round(view.getHeight() * y);
            return at;
        });
    }

    private int[] center(View view) throws Exception { return inside(view, 0.5f, 0.5f); }

    private int[] item(PaneView pane, String name) throws Exception {
        return ui(() -> {
            int i = index(pane, name);
            check(i >= 0, name + " is not listed");
            pane.files.reveal(i);
            return pane.files.screenPoint(i);
        });
    }

    /** The checkbox in the corner of an item in icon view. */
    private int[] gridBox(PaneView pane, String name) throws Exception {
        int[] middle = item(pane, name);
        return ui(() -> {
            int[] at = new int[2];
            pane.files.getLocationOnScreen(at);
            android.graphics.Rect r = pane.files.nameRect(pane.tab().selection.indexOf(name));
            int top = 2 * (middle[1] - at[1]) - r.bottom;
            return new int[] {at[0] + r.left + dp(12), at[1] + top + dp(12)};
        });
    }

    private boolean popupOpen() throws Exception {
        MenuOverlay menus = (MenuOverlay) field(activity, "menus");
        return menus.isOpen();
    }

    /** Where a labelled row of the open popup menu is on the screen. */
    private int[] popupRow(String label) throws Exception {
        SystemClock.sleep(300);
        return ui(() -> {
            View menus = (View) field(activity, "menus");
            Object panel = ((List<?>) field(menus, "panels")).get(0);
            MenuList list = (MenuList) field(panel, "menu");
            Method rowTop = panel.getClass().getDeclaredMethod("rowTop", int.class);
            rowTop.setAccessible(true);
            for (int i = 0; i < list.items.size(); i++) {
                if (list.items.get(i).label.equals(label)) {
                    int[] at = new int[2];
                    ((View) panel).getLocationOnScreen(at);
                    at[0] += dp(40);
                    at[1] += (Integer) rowTop.invoke(panel, i) + dp(14);
                    return at;
                }
            }
            throw new AssertionError("No menu entry " + label);
        });
    }

    private void type(PaneView pane, String name) throws Exception {
        SystemClock.sleep(500);
        ui(() -> {
            ((EditText) field(pane, "editor")).setText(name);
            return null;
        });
        key(KeyEvent.KEYCODE_ENTER, 0);
    }

    private static Object field(Object of, String name) throws Exception {
        for (Class<?> c = of.getClass(); c != null; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f.get(of);
            } catch (NoSuchFieldException ignored) {
                // Look in the parent class.
            }
        }
        throw new NoSuchFieldException(name);
    }

    private AccessibilityNodeInfo findText(String text) {
        AccessibilityNodeInfo root = getUiAutomation().getRootInActiveWindow();
        if (root == null) return null;
        List<AccessibilityNodeInfo> found = root.findAccessibilityNodeInfosByText(text);
        return found.isEmpty() ? null : found.get(0);
    }

    /** Waits until all of these can be read on screen. Must not run on the app's own thread. */
    private void waitForText(String... texts) {
        long end = SystemClock.uptimeMillis() + 30000;
        for (String text : texts) {
            while (findText(text) == null) {
                if (SystemClock.uptimeMillis() > end) throw new AssertionError("Never showed: " + text);
                SystemClock.sleep(300);
            }
        }
    }

    private void pressText(String text) throws Exception {
        SystemClock.sleep(400);
        AccessibilityNodeInfo root = getUiAutomation().getRootInActiveWindow();
        check(root != null, "no window");
        for (AccessibilityNodeInfo node : root.findAccessibilityNodeInfosByText(text)) {
            if (node.isClickable() && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return;
        }
        throw new AssertionError("No button " + text);
    }

    /** Clicks the row of a dialog's list that reads exactly this, or starts with it. */
    private void pressItem(String text) throws Exception {
        SystemClock.sleep(400);
        AccessibilityNodeInfo root = getUiAutomation().getRootInActiveWindow();
        check(root != null, "no window");
        for (AccessibilityNodeInfo node : root.findAccessibilityNodeInfosByText(text)) {
            if (String.valueOf(node.getText()).startsWith(text)) {
                android.graphics.Rect r = new android.graphics.Rect();
                node.getBoundsInScreen(r);
                click(new int[] {r.centerX(), r.centerY()});
                return;
            }
        }
        throw new AssertionError("No entry " + text);
    }

    // ---- Input

    /** Moves the held mouse button from one place to another. */
    private void glide(long down, int[] from, int[] to) {
        for (int i = 1; i <= 12; i++) {
            SystemClock.sleep(30);
            mouse(down, MotionEvent.ACTION_MOVE, from[0] + (to[0] - from[0]) * i / 12f,
                    from[1] + (to[1] - from[1]) * i / 12f, MotionEvent.BUTTON_PRIMARY, 0);
        }
        SystemClock.sleep(250);
    }

    private void inject(InputEvent event) {
        check(getUiAutomation().injectInputEvent(event, true), "input was refused");
    }

    private static KeyEvent keyEvent(long down, int action, int code, int meta) {
        return new KeyEvent(down, SystemClock.uptimeMillis(), action, code, 0, meta,
                KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD);
    }

    private void key(int code, int meta) {
        long down = SystemClock.uptimeMillis();
        boolean ctrl = (meta & KeyEvent.META_CTRL_ON) != 0;
        if (ctrl) inject(keyEvent(down, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_CTRL_LEFT, meta));
        inject(keyEvent(down, KeyEvent.ACTION_DOWN, code, meta));
        inject(keyEvent(down, KeyEvent.ACTION_UP, code, meta));
        if (ctrl) inject(keyEvent(down, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_CTRL_LEFT, 0));
        SystemClock.sleep(250);
    }

    private void hold(int code, long millis) {
        long down = SystemClock.uptimeMillis();
        inject(keyEvent(down, KeyEvent.ACTION_DOWN, code, 0));
        SystemClock.sleep(millis);
        inject(keyEvent(down, KeyEvent.ACTION_UP, code, 0));
        SystemClock.sleep(250);
    }

    private void mouse(long down, int action, float x, float y, int buttons, int meta) {
        MotionEvent.PointerProperties pointer = new MotionEvent.PointerProperties();
        pointer.id = 0;
        pointer.toolType = MotionEvent.TOOL_TYPE_MOUSE;
        MotionEvent.PointerCoords at = new MotionEvent.PointerCoords();
        at.x = x;
        at.y = y;
        at.pressure = buttons != 0 ? 1 : 0;
        at.size = 1;
        MotionEvent event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, 1,
                new MotionEvent.PointerProperties[] {pointer}, new MotionEvent.PointerCoords[] {at},
                meta, buttons, 1, 1, 0, 0, InputDevice.SOURCE_MOUSE, 0);
        inject(event);
        event.recycle();
    }

    private void hover(int[] p) {
        mouse(SystemClock.uptimeMillis(), MotionEvent.ACTION_HOVER_MOVE, p[0], p[1], 0, 0);
        SystemClock.sleep(200);
    }

    private void mouseClick(int[] p, int button, int meta) {
        long down = SystemClock.uptimeMillis();
        mouse(down, MotionEvent.ACTION_DOWN, p[0], p[1], button, meta);
        SystemClock.sleep(60);
        mouse(down, MotionEvent.ACTION_UP, p[0], p[1], 0, meta);
        SystemClock.sleep(350);
    }

    private void click(int[] p) { mouseClick(p, MotionEvent.BUTTON_PRIMARY, 0); }

    private void rightClick(int[] p) {
        SystemClock.sleep(300);
        mouseClick(p, MotionEvent.BUTTON_SECONDARY, 0);
    }

    private void drag(int[] from, int[] to, int meta) {
        SystemClock.sleep(500);
        long down = SystemClock.uptimeMillis();
        mouse(down, MotionEvent.ACTION_DOWN, from[0], from[1], MotionEvent.BUTTON_PRIMARY, meta);
        for (int i = 1; i <= 12; i++) {
            SystemClock.sleep(30);
            mouse(down, MotionEvent.ACTION_MOVE, from[0] + (to[0] - from[0]) * i / 12f,
                    from[1] + (to[1] - from[1]) * i / 12f, MotionEvent.BUTTON_PRIMARY, meta);
        }
        SystemClock.sleep(200);
        mouse(down, MotionEvent.ACTION_UP, to[0], to[1], 0, meta);
        SystemClock.sleep(350);
    }
}
