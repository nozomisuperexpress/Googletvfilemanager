package app.tvfiles.ui;

import app.tvfiles.core.Json;
import app.tvfiles.core.Loc;
import app.tvfiles.core.Selection;
import app.tvfiles.core.Sorter;
import java.util.HashMap;
import java.util.Map;

/** One folder view, with its own display and sort settings. */
final class Tab {
    static final int[] ICON_SIZES = {32, 48, 64, 80, 96, 128, 160, 192, 256};

    Loc loc;
    boolean grid = true;
    int iconDp = 80;
    Sorter.Key sort = Sorter.Key.NAME;
    boolean ascending = true;

    final Selection selection = new Selection();
    /** The item last focused in each folder, so going back returns to it. */
    final Map<Loc, String> remembered = new HashMap<>();
    int scroll;
    boolean loading;
    String error;
    int generation;

    Tab(Loc loc) { this.loc = loc; }

    Tab copy() {
        Tab t = new Tab(loc);
        t.grid = grid;
        t.iconDp = iconDp;
        t.sort = sort;
        t.ascending = ascending;
        return t;
    }

    Map<String, Object> save() {
        return Json.map("loc", loc.toString(), "grid", grid, "icon", iconDp,
                "sort", sort.name(), "asc", ascending);
    }

    static Tab restore(Map<String, Object> m, Loc fallback) {
        Tab t = new Tab(Loc.parse(Json.string(m, "loc", null), fallback));
        t.grid = !Boolean.FALSE.equals(m.get("grid"));
        t.iconDp = (int) Math.max(ICON_SIZES[0],
                Math.min(ICON_SIZES[ICON_SIZES.length - 1], Json.number(m, "icon", 80)));
        try {
            t.sort = Sorter.Key.valueOf(Json.string(m, "sort", "NAME"));
        } catch (IllegalArgumentException ignored) {
            // Keep the default.
        }
        t.ascending = !Boolean.FALSE.equals(m.get("asc"));
        return t;
    }

    /** Steps the icon size up or down. */
    void resize(int steps) {
        int best = 0;
        for (int i = 0; i < ICON_SIZES.length; i++) {
            if (Math.abs(ICON_SIZES[i] - iconDp) < Math.abs(ICON_SIZES[best] - iconDp)) best = i;
        }
        iconDp = ICON_SIZES[Math.max(0, Math.min(ICON_SIZES.length - 1, best + steps))];
    }
}
