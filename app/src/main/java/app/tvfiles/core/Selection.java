package app.tvfiles.core;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Cursor and selected items for one tab. Items are remembered by name so that
 * re-sorting or refreshing keeps the selection.
 */
public final class Selection {
    private final Set<String> selected = new LinkedHashSet<>();
    private List<Entry> items = new ArrayList<>();
    private int cursor = -1;
    private int anchor = -1;
    /** Remote "selection mode": OK toggles items and moving keeps them. */
    private boolean marking;

    public void setItems(List<Entry> newItems) {
        String cursorName = name(cursor);
        String anchorName = name(anchor);
        int oldCursor = cursor;
        items = newItems;
        Set<String> present = new HashSet<>();
        for (Entry e : items) present.add(e.name);
        selected.retainAll(present);
        if (selected.isEmpty()) marking = false;
        cursor = indexOf(cursorName);
        if (cursor < 0) cursor = items.isEmpty() ? -1 : Math.max(0, Math.min(oldCursor, items.size() - 1));
        anchor = indexOf(anchorName);
    }

    public List<Entry> items() { return items; }
    public int cursor() { return cursor; }
    public boolean marking() { return marking; }
    public int count() { return selected.size(); }

    public Entry cursorEntry() {
        return cursor >= 0 && cursor < items.size() ? items.get(cursor) : null;
    }

    public boolean isSelected(int i) {
        return selected.contains(name(i));
    }

    public int indexOf(String name) {
        if (name == null) return -1;
        for (int i = 0; i < items.size(); i++) if (items.get(i).name.equals(name)) return i;
        return -1;
    }

    private String name(int i) {
        return i >= 0 && i < items.size() ? items.get(i).name : null;
    }

    /** Keyboard or remote movement. */
    public void moveTo(int i, boolean extend) {
        if (i < 0 || i >= items.size()) return;
        if (extend) {
            if (anchor < 0) anchor = Math.max(cursor, 0);
            selectRange(anchor, i);
        } else {
            if (!marking) selected.clear();
            anchor = i;
        }
        cursor = i;
    }

    /** Mouse click on an item. */
    public void click(int i, boolean ctrl, boolean shift) {
        if (i < 0 || i >= items.size()) return;
        if (shift) {
            if (anchor < 0) anchor = Math.max(cursor, 0);
            if (!ctrl) selected.clear();
            addRange(anchor, i);
        } else if (ctrl) {
            flip(i);
            anchor = i;
        } else {
            selected.clear();
            selected.add(name(i));
            anchor = i;
            marking = false;
        }
        cursor = i;
    }

    /**
     * A context menu opened on an item: it keeps a selection that includes the item,
     * and otherwise selects just that one. An index of -1 means empty space.
     */
    public void context(int i) {
        if (i < 0 || i >= items.size()) {
            clear();
            return;
        }
        if (!isSelected(i)) click(i, false, false);
        cursor = i;
    }

    public boolean allSelected() { return !items.isEmpty() && selected.size() == items.size(); }

    /** Toggle from a checkbox, Play/Pause, or OK while marking. */
    public void toggle(int i) {
        if (i < 0 || i >= items.size()) return;
        flip(i);
        cursor = i;
        anchor = i;
        marking = !selected.isEmpty();
    }

    private void flip(int i) {
        if (!selected.remove(name(i))) selected.add(name(i));
    }

    private void selectRange(int a, int b) {
        selected.clear();
        addRange(a, b);
    }

    private void addRange(int a, int b) {
        for (int i = Math.min(a, b); i <= Math.max(a, b); i++) selected.add(name(i));
    }

    public Set<String> snapshot() { return new LinkedHashSet<>(selected); }

    /** Rubber-band selection: base plus whatever the box covers. */
    public void box(Set<String> base, Collection<Integer> hits) {
        selected.clear();
        selected.addAll(base);
        for (int i : hits) {
            selected.add(name(i));
            cursor = i;
        }
    }

    /** Selects exactly the named items, ready for more to be added with a remote. */
    public void select(Collection<String> names) {
        selected.clear();
        Set<String> wanted = new HashSet<>(names);
        for (int i = 0; i < items.size(); i++) {
            if (!wanted.contains(items.get(i).name)) continue;
            if (selected.isEmpty()) cursor = anchor = i;
            selected.add(items.get(i).name);
        }
        marking = !selected.isEmpty();
    }

    public void selectAll() {
        for (Entry e : items) selected.add(e.name);
        marking = !selected.isEmpty();
    }

    public void clear() {
        selected.clear();
        marking = false;
    }

    public void focus(String name) {
        int i = indexOf(name);
        if (i >= 0) cursor = anchor = i;
    }

    /** What an action applies to: the selection, otherwise the item under the cursor. */
    public List<Entry> targets() {
        List<Entry> out = new ArrayList<>();
        for (Entry e : items) if (selected.contains(e.name)) out.add(e);
        if (out.isEmpty() && cursorEntry() != null) out.add(cursorEntry());
        return out;
    }
}
