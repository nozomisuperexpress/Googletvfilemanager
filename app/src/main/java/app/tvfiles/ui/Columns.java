package app.tvfiles.ui;

import android.content.Context;
import app.tvfiles.App;
import app.tvfiles.core.Virtual;

/** Where the columns of the details view start, shared by the headings and the rows. */
final class Columns {
    static final int CHECK_DP = 30;
    private static final int NAME_MIN_DP = 140;

    final int check, size, type, date, width;
    /** True for gathered lists, where the type column shows each item's folder instead. */
    final boolean places;

    private Columns(int check, int size, int type, int date, int width, boolean places) {
        this.check = check;
        this.size = size;
        this.type = type;
        this.date = date;
        this.width = width;
        this.places = places;
    }

    static Columns of(Context c, Tab t, int width) {
        boolean places = Virtual.isVirtual(t.loc);
        int check = Ui.dp(c, CHECK_DP);
        float size = Ui.dp(c, t.widths[Tab.SIZE]);
        float type = Ui.dp(c, t.widths[places ? Tab.PLACE : Tab.TYPE]);
        float date = Ui.dp(c, t.widths[Tab.DATE]);
        // Item counts, such as "1,234 items", need more than a type does.
        if (!places && App.get().settings().folderSizes()) type = Math.max(type, Ui.dp(c, 78));
        // In a narrow pane the other columns shrink to leave room for names.
        float room = width - check - Ui.dp(c, NAME_MIN_DP);
        float sum = size + type + date;
        if (sum > room && sum > 0) {
            float k = Math.max(0.3f, room / sum);
            size *= k;
            type *= k;
            date *= k;
        }
        int dateAt = Math.round(width - date);
        int typeAt = Math.round(dateAt - type);
        return new Columns(check, Math.round(typeAt - size), typeAt, dateAt, width, places);
    }
}
