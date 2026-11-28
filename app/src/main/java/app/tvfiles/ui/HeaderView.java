package app.tvfiles.ui;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.MotionEvent;
import android.view.PointerIcon;
import android.view.View;
import app.tvfiles.core.Selection;
import app.tvfiles.core.Sorter;
import app.tvfiles.core.Virtual;

/**
 * Column headings of the details view: click to sort, drag an edge to resize, and a box that
 * selects everything. Remote users sort with the toolbar button instead.
 */
final class HeaderView extends View {
    private final PaneView pane;
    private final TextPaint text = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private int edge = -1;
    private boolean resized;
    private float downX;

    HeaderView(MainActivity host, PaneView pane) {
        super(host);
        this.pane = pane;
        text.setTextSize(11 * getResources().getDisplayMetrics().scaledDensity);
    }

    private int dp(float v) { return Ui.dp(getContext(), v); }

    @Override protected void onMeasure(int w, int h) {
        setMeasuredDimension(MeasureSpec.getSize(w), dp(24));
    }

    @Override protected void onDraw(Canvas canvas) {
        canvas.drawColor(Ui.PANEL);
        Tab t = pane.tab();
        Columns c = Columns.of(getContext(), t, getWidth());
        Selection s = t.selection;
        int box = s.allSelected() ? FileView.CHECKED : s.count() > 0 ? FileView.PARTLY : FileView.EMPTY;
        FileView.checkbox(getContext(), canvas, paint, c.check / 2f, getHeight() / 2f, box);
        title(canvas, "Name", Sorter.Key.NAME, c.check, c.size);
        title(canvas, "Size", Sorter.Key.SIZE, c.size, c.type);
        title(canvas, c.places ? "Location" : pane.comparing() ? "Compared" : "Type",
                c.places ? null : Sorter.Key.TYPE, c.type, c.date);
        title(canvas, Virtual.isTrash(t.loc) ? "Deleted" : "Date", Sorter.Key.DATE, c.date, c.width);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0xFF3A404D);
        for (int x : new int[] {c.size, c.type, c.date}) {
            canvas.drawRect(x - dp(4), dp(5), x - dp(3), getHeight() - dp(5), paint);
        }
        canvas.drawRect(0, getHeight() - dp(1), getWidth(), getHeight(), paint);
    }

    private void title(Canvas canvas, String label, Sorter.Key key, int from, int to) {
        Tab t = pane.tab();
        boolean sorted = key != null && key == t.sort;
        if (sorted) label += t.ascending ? " ↑" : " ↓";
        text.setColor(sorted ? Ui.TEXT : Ui.DIM);
        canvas.drawText(TextUtils.ellipsize(label, text, Math.max(0, to - from - dp(6)),
                TextUtils.TruncateAt.END).toString(), from + dp(1),
                getHeight() / 2f - (text.ascent() + text.descent()) / 2, text);
    }

    /** The column edge near a position: 0 size, 1 type, 2 date, or -1. */
    private int edgeAt(float x) {
        Columns c = Columns.of(getContext(), pane.tab(), getWidth());
        int[] at = {c.size, c.type, c.date};
        for (int i = 0; i < at.length; i++) {
            if (Math.abs(x - (at[i] - dp(3))) <= dp(8)) return i;
        }
        return -1;
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        float x = event.getX();
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = x;
                edge = edgeAt(x);
                resized = false;
                return true;
            case MotionEvent.ACTION_MOVE:
                if (edge >= 0 && (resized || Math.abs(x - downX) > dp(3))) resize(x);
                return true;
            case MotionEvent.ACTION_UP:
                if (!resized) click(x);
                edge = -1;
                return true;
            case MotionEvent.ACTION_CANCEL:
                edge = -1;
                return true;
            default:
                return true;
        }
    }

    private void resize(float x) {
        Tab t = pane.tab();
        Columns c = Columns.of(getContext(), t, getWidth());
        float density = getResources().getDisplayMetrics().density;
        int middle = c.places ? Tab.PLACE : Tab.TYPE;
        if (!resized) {
            // Start from the widths on screen, which may have been shrunk to fit.
            t.widths[Tab.SIZE] = Math.round((c.type - c.size) / density);
            t.widths[middle] = Math.round((c.date - c.type) / density);
            t.widths[Tab.DATE] = Math.round((c.width - c.date) / density);
            resized = true;
        }
        float at = x + dp(3);
        int index = edge == 0 ? Tab.SIZE : edge == 1 ? middle : Tab.DATE;
        float end = edge == 0 ? c.type : edge == 1 ? c.date : c.width;
        t.widths[index] = Math.max(40, Math.min(500, Math.round((end - at) / density)));
        invalidate();
        pane.files.refresh(false);
    }

    private void click(float x) {
        Tab t = pane.tab();
        Columns c = Columns.of(getContext(), t, getWidth());
        if (x < c.check) {
            if (t.selection.allSelected()) t.selection.clear();
            else t.selection.selectAll();
            pane.updateStatus();
            pane.files.invalidate();
        } else if (x < c.size) {
            pane.sortBy(Sorter.Key.NAME);
        } else if (x < c.type) {
            pane.sortBy(Sorter.Key.SIZE);
        } else if (x >= c.date) {
            pane.sortBy(Sorter.Key.DATE);
        } else if (!c.places) {
            pane.sortBy(Sorter.Key.TYPE);
        }
    }

    @Override public PointerIcon onResolvePointerIcon(MotionEvent event, int pointer) {
        if (edge >= 0 || edgeAt(event.getX(pointer)) >= 0) {
            return PointerIcon.getSystemIcon(getContext(), PointerIcon.TYPE_HORIZONTAL_DOUBLE_ARROW);
        }
        return super.onResolvePointerIcon(event, pointer);
    }
}
