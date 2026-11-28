package app.tvfiles.core;

import java.util.ArrayList;
import java.util.List;

/** Geometry of a file view, in content coordinates (pixels, before scrolling). */
public final class Layout {
    public static final int LEFT = 0, RIGHT = 1, UP = 2, DOWN = 3;
    /** Returned by navigate when movement would leave the view. */
    public static final int EDGE = -1;

    public final boolean grid;
    public final int columns;
    public final int cellWidth;
    public final int cellHeight;
    public final int gap;
    public final int count;
    private final int width;

    private Layout(boolean grid, int width, int columns, int cellWidth, int cellHeight, int gap, int count) {
        this.grid = grid;
        this.width = width;
        this.columns = columns;
        this.cellWidth = cellWidth;
        this.cellHeight = cellHeight;
        this.gap = gap;
        this.count = count;
    }

    public static Layout grid(int width, int minCellWidth, int cellHeight, int gap, int count) {
        int columns = Math.max(1, (width - gap) / (minCellWidth + gap));
        int cellWidth = Math.max(1, (width - gap) / columns - gap);
        return new Layout(true, width, columns, cellWidth, cellHeight, gap, count);
    }

    public static Layout list(int width, int rowHeight, int count) {
        return new Layout(false, width, 1, Math.max(1, width), rowHeight, 0, count);
    }

    public int left(int i) { return gap + (i % columns) * (cellWidth + gap); }
    public int top(int i) { return gap + (i / columns) * (cellHeight + gap); }

    public int contentHeight() {
        int rows = (count + columns - 1) / columns;
        return gap + rows * (cellHeight + gap);
    }

    /** The item whose cell contains the point, or -1 for gaps and empty space. */
    public int indexAt(int x, int y) {
        if (x < gap || y < gap || x >= width) return -1;
        int col = (x - gap) / (cellWidth + gap);
        int row = (y - gap) / (cellHeight + gap);
        if (col >= columns) return -1;
        if ((x - gap) % (cellWidth + gap) >= cellWidth) return -1;
        if ((y - gap) % (cellHeight + gap) >= cellHeight) return -1;
        int i = row * columns + col;
        return i < count ? i : -1;
    }

    /** All items touching the rectangle; corners may be given in any order. */
    public List<Integer> intersecting(int x1, int y1, int x2, int y2) {
        int l = Math.min(x1, x2), r = Math.max(x1, x2);
        int t = Math.min(y1, y2), b = Math.max(y1, y2);
        List<Integer> out = new ArrayList<>();
        int firstRow = Math.max(0, (t - gap) / (cellHeight + gap));
        for (int i = firstRow * columns; i < count && top(i) <= b; i++) {
            if (left(i) <= r && left(i) + cellWidth > l && top(i) + cellHeight > t) out.add(i);
        }
        return out;
    }

    public int navigate(int from, int direction) {
        if (count == 0) return EDGE;
        if (from < 0) return 0;
        switch (direction) {
            case LEFT:
                return from % columns == 0 ? EDGE : from - 1;
            case RIGHT:
                return from % columns == columns - 1 || (grid && from == count - 1) || !grid ? EDGE : from + 1;
            case UP:
                return from < columns ? EDGE : from - columns;
            default:
                if (from + columns < count) return from + columns;
                // A shorter last row is still reachable.
                return from / columns < (count - 1) / columns ? count - 1 : EDGE;
        }
    }

    public int scrollToShow(int i, int scroll, int viewHeight) {
        if (i < 0) return clampScroll(scroll, viewHeight);
        int top = top(i) - gap;
        int bottom = top(i) + cellHeight + gap;
        if (top < scroll) scroll = top;
        else if (bottom > scroll + viewHeight) scroll = bottom - viewHeight;
        return clampScroll(scroll, viewHeight);
    }

    public int clampScroll(int scroll, int viewHeight) {
        return Math.max(0, Math.min(scroll, contentHeight() - viewHeight));
    }
}
