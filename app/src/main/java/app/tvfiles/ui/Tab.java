package app.tvfiles.ui;

import app.tvfiles.core.History;
import app.tvfiles.core.Json;
import app.tvfiles.core.Loc;
import app.tvfiles.core.Progress;
import app.tvfiles.core.Selection;
import app.tvfiles.core.Sorter;
import app.tvfiles.core.Virtual;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** One folder view, with its own history, display and sort settings. */
final class Tab {
    static final int[] ICON_SIZES = {32, 48, 64, 80, 96, 128, 160, 192, 256};
    /** Column widths in details view: size, type, date, and location in gathered lists. */
    static final int SIZE = 0, TYPE = 1, DATE = 2, PLACE = 3;

    Loc loc;
    /** Which pane it belongs to, remembered while all tabs share one in the tabs-only view. */
    int side;
    /** Larger for tabs shown more recently. */
    long seen;
    boolean grid = true;
    int iconDp = 80;
    Sorter.Key sort = Sorter.Key.NAME;
    boolean ascending = true;
    final int[] widths = {70, 52, 112, 150};

    final History history = new History();
    final Selection selection = new Selection();
    /** Everything in the folder, including what compare mode may be leaving out of the list. */
    List<app.tvfiles.core.Entry> all = new ArrayList<>();
    /** The item last focused in each folder, so going back returns to it. */
    final Map<Loc, String> remembered = new HashMap<>();
    int scroll;
    boolean loading;
    String error;
    /** A remark about a gathered list, such as how a search went. */
    String note = "";
    int generation;
    Progress search;

    Tab(Loc loc) { this.loc = loc; }

    Tab copy(Loc at) {
        Tab t = new Tab(at);
        t.side = side;
        t.grid = grid;
        t.iconDp = iconDp;
        t.sort = sort;
        t.ascending = ascending;
        System.arraycopy(widths, 0, t.widths, 0, widths.length);
        return t;
    }

    Map<String, Object> save() {
        // A search isn't repeated at the next start; its folder is reopened.
        Loc keep = Virtual.isSearch(loc) ? Virtual.base(loc) : loc;
        List<Object> columns = new ArrayList<>();
        for (int w : widths) columns.add(w);
        return Json.map("loc", keep.toString(), "side", side, "grid", grid, "icon", iconDp,
                "sort", sort.name(), "asc", ascending, "columns", columns);
    }

    static Tab restore(Map<String, Object> m, Loc fallback) {
        Tab t = new Tab(Loc.parse(Json.string(m, "loc", null), fallback));
        t.side = Json.number(m, "side", 0) == 1 ? 1 : 0;
        t.grid = !Boolean.FALSE.equals(m.get("grid"));
        t.iconDp = (int) Math.max(ICON_SIZES[0],
                Math.min(ICON_SIZES[ICON_SIZES.length - 1], Json.number(m, "icon", 80)));
        try {
            t.sort = Sorter.Key.valueOf(Json.string(m, "sort", "NAME"));
        } catch (IllegalArgumentException ignored) {
            // Keep the default.
        }
        t.ascending = !Boolean.FALSE.equals(m.get("asc"));
        if (m.get("columns") instanceof List) {
            List<?> columns = (List<?>) m.get("columns");
            for (int i = 0; i < t.widths.length && i < columns.size(); i++) {
                if (columns.get(i) instanceof Number) {
                    t.widths[i] = Math.max(40, Math.min(500, ((Number) columns.get(i)).intValue()));
                }
            }
        }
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
