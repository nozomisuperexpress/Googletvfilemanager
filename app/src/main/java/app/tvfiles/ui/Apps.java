package app.tvfiles.ui;

import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import app.tvfiles.App;
import app.tvfiles.R;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The other apps on the TV whose icons are kept in the sidebar, for going straight to them. */
final class Apps {
    static final class Info {
        final String id;
        final String label;
        final Drawable icon;

        private Info(String id, String label, Drawable icon) {
            this.id = id;
            this.label = label;
            this.icon = icon;
        }
    }

    private Apps() {}

    /** How to start an app, preferring its TV form; null if it has none or is gone. */
    private static Intent launch(Context c, String id) {
        PackageManager pm = c.getPackageManager();
        Intent intent = pm.getLeanbackLaunchIntentForPackage(id);
        return intent != null ? intent : pm.getLaunchIntentForPackage(id);
    }

    private static Info info(PackageManager pm, ActivityInfo activity) {
        // Some TV apps have only the wide banner and no icon of their own.
        Drawable icon = activity.getIconResource() != 0 ? activity.loadIcon(pm) : activity.loadBanner(pm);
        if (icon == null) icon = activity.loadIcon(pm);
        return new Info(activity.packageName, String.valueOf(activity.applicationInfo.loadLabel(pm)), icon);
    }

    /** The chosen apps that are still installed, in the chosen order. */
    static List<Info> chosen(Context c) {
        PackageManager pm = c.getPackageManager();
        List<Info> out = new ArrayList<>();
        for (String id : App.get().settings().apps()) {
            Intent intent = launch(c, id);
            if (intent == null) continue;
            ActivityInfo activity = intent.resolveActivityInfo(pm, 0);
            if (activity != null) out.add(info(pm, activity));
        }
        return out;
    }

    /** Every app that can be started, by name. Slow enough to run in the background. */
    private static List<Info> installed(Context c) {
        PackageManager pm = c.getPackageManager();
        Map<String, Info> out = new LinkedHashMap<>();
        for (String category : new String[] {Intent.CATEGORY_LEANBACK_LAUNCHER, Intent.CATEGORY_LAUNCHER}) {
            Intent query = new Intent(Intent.ACTION_MAIN).addCategory(category);
            for (ResolveInfo r : pm.queryIntentActivities(query, 0)) {
                String id = r.activityInfo.packageName;
                if (!id.equals(c.getPackageName()) && !out.containsKey(id)) out.put(id, info(pm, r.activityInfo));
            }
        }
        List<Info> list = new ArrayList<>(out.values());
        list.sort((a, b) -> a.label.compareToIgnoreCase(b.label));
        return list;
    }

    static void open(MainActivity host, String id) {
        Intent intent = launch(host, id);
        try {
            if (intent == null) throw new ActivityNotFoundException();
            host.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (ActivityNotFoundException | SecurityException e) {
            Ui.toast(host, "That app can't be opened");
        }
    }

    /** Ticks the apps to show. */
    static void choose(MainActivity host) {
        Handler main = new Handler(Looper.getMainLooper());
        new Thread(() -> {
            List<Info> all = installed(host.getApplicationContext());
            main.post(() -> {
                if (!host.isDestroyed()) choose(host, all);
            });
        }, "list-apps").start();
    }

    private static void choose(MainActivity host, List<Info> all) {
        if (all.isEmpty()) {
            Ui.message(host, "Apps", "No other apps were found.");
            return;
        }
        List<String> before = App.get().settings().apps();
        LinearLayout list = new LinearLayout(host);
        list.setOrientation(LinearLayout.VERTICAL);
        int pad = Ui.dp(host, 20);
        list.setPadding(pad, 0, pad, 0);
        List<CheckBox> boxes = new ArrayList<>();
        for (Info app : all) {
            CheckBox box = new CheckBox(host);
            box.setText(app.label);
            box.setTextSize(14);
            box.setChecked(before.contains(app.id));
            // The icon is shared with other uses, so it gets its own size here.
            Drawable.ConstantState state = app.icon.getConstantState();
            Drawable icon = state == null ? app.icon : state.newDrawable().mutate();
            int size = Ui.dp(host, 28);
            icon.setBounds(0, 0, size, size);
            box.setCompoundDrawablesRelative(icon, null, null, null);
            box.setCompoundDrawablePadding(Ui.dp(host, 10));
            box.setPadding(Ui.dp(host, 10), Ui.dp(host, 6), 0, Ui.dp(host, 6));
            boxes.add(box);
            list.addView(box);
        }
        ScrollView scroll = new ScrollView(host);
        scroll.addView(list);
        new AlertDialog.Builder(host)
                .setTitle("Apps to show in the sidebar")
                .setView(scroll)
                .setPositiveButton("Save", (d, w) -> {
                    List<String> ticked = new ArrayList<>();
                    for (int i = 0; i < all.size(); i++) if (boxes.get(i).isChecked()) ticked.add(all.get(i).id);
                    // Those already there keep their places; new ones follow.
                    List<String> order = new ArrayList<>();
                    for (String id : before) if (ticked.contains(id)) order.add(id);
                    for (String id : ticked) if (!order.contains(id)) order.add(id);
                    save(host, order);
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private static void save(MainActivity host, List<String> apps) {
        App.get().settings().setApps(apps);
        host.appsChanged();
    }

    static void menu(MainActivity host, Info app) {
        List<String> apps = App.get().settings().apps();
        int at = apps.indexOf(app.id);
        MenuList m = new MenuList();
        m.add(R.drawable.ic_open, "Open " + app.label, () -> open(host, app.id)).bold();
        m.add(R.drawable.ic_info, "App info (storage, uninstall)", () -> {
            try {
                host.startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:" + app.id)));
            } catch (ActivityNotFoundException | SecurityException e) {
                Ui.toast(host, "This TV has no settings page for that");
            }
        });
        m.divider();
        m.add(R.drawable.ic_up, "Move earlier", () -> move(host, app.id, -1)).enabled(at > 0);
        m.add(R.drawable.ic_forward, "Move later", () -> move(host, app.id, 1))
                .enabled(at >= 0 && at < apps.size() - 1);
        m.add(R.drawable.ic_close, "Remove from sidebar", () -> {
            List<String> left = App.get().settings().apps();
            left.remove(app.id);
            save(host, left);
        });
        m.add(R.drawable.ic_add, "Choose apps…", () -> choose(host));
        host.showMenu(m, app.label);
    }

    private static void move(MainActivity host, String id, int by) {
        List<String> apps = App.get().settings().apps();
        int at = apps.indexOf(id);
        if (at < 0 || at + by < 0 || at + by >= apps.size()) return;
        java.util.Collections.swap(apps, at, at + by);
        save(host, apps);
    }
}
