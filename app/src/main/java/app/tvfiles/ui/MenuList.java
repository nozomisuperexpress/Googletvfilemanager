package app.tvfiles.ui;

import android.app.Activity;
import android.app.AlertDialog;
import java.util.ArrayList;
import java.util.List;

/**
 * The actions of one menu. The same list is shown either as a compact menu at the mouse pointer
 * or as a large list that is easy to use with a remote.
 */
final class MenuList {
    static final class Item {
        final int icon;
        final String label;
        final Runnable action;
        final MenuList sub;
        final boolean divider;
        String shortcut = "";
        boolean enabled = true;
        boolean bold;

        private Item(int icon, String label, Runnable action, MenuList sub, boolean divider) {
            this.icon = icon;
            this.label = label;
            this.action = action;
            this.sub = sub;
            this.divider = divider;
        }

        Item shortcut(String keys) {
            shortcut = keys;
            return this;
        }

        Item enabled(boolean value) {
            enabled = value;
            return this;
        }

        Item bold() {
            bold = true;
            return this;
        }
    }

    final List<Item> items = new ArrayList<>();

    Item add(int icon, String label, Runnable action) {
        Item item = new Item(icon, label, action, null, false);
        items.add(item);
        return item;
    }

    Item add(String label, Runnable action) { return add(0, label, action); }

    Item sub(int icon, String label, MenuList menu) {
        Item item = new Item(icon, label, null, menu, false);
        items.add(item);
        return item;
    }

    MenuList divider() {
        if (!items.isEmpty() && !items.get(items.size() - 1).divider) {
            items.add(new Item(0, "", null, null, true));
        }
        return this;
    }

    /** The large form: unavailable actions are left out and submenus open in turn. */
    void showLarge(Activity activity, String title) {
        List<Item> shown = new ArrayList<>();
        for (Item i : items) if (!i.divider && i.enabled) shown.add(i);
        String[] labels = new String[shown.size()];
        for (int i = 0; i < labels.length; i++) {
            Item item = shown.get(i);
            labels[i] = item.sub != null ? item.label + "  ▸" : item.label;
        }
        new AlertDialog.Builder(activity)
                .setTitle(title)
                .setItems(labels, (d, i) -> {
                    Item item = shown.get(i);
                    if (item.sub != null) item.sub.showLarge(activity, item.label);
                    else item.action.run();
                })
                .show();
    }
}
