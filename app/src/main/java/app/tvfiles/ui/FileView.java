package app.tvfiles.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import app.tvfiles.core.Entry;
import app.tvfiles.core.Format;
import app.tvfiles.core.Fs;
import app.tvfiles.core.Layout;
import app.tvfiles.core.PathUtil;
import app.tvfiles.core.Selection;
import java.util.List;
import java.util.Set;

/**
 * Draws one folder as icons or details and handles remote, keyboard and mouse input,
 * including box selection and the start of drag and drop.
 */
final class FileView extends View {
    static final int SIZE_DP = 70;
    static final int TYPE_DP = 52;
    static final int DATE_DP = 112;

    private enum Mode { IDLE, PRESSED, DRAGGING, BOXING }

    private final PaneView pane;
    private final MainActivity host;
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bitmapPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final TextPaint name = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint detail = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint badge = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final Rect source = new Rect();
    private final Path shape = new Path();
    private Layout layout = Layout.list(1, 1, 0);

    private Mode mode = Mode.IDLE;
    private float downX, downY, lastX, lastY;
    private int downIndex = -1;
    private int boxX, boxY;
    private Set<String> boxBase;
    private long lastClickTime;
    private String lastClickName;
    private int hover = -1;
    private int dropIndex = -1;
    private boolean dropHere;
    private boolean okDown, okLong;
    private float wheel;

    private final Runnable longOk = () -> {
        if (!okDown) return;
        okLong = true;
        openMenu(false);
    };

    private final Runnable boxScroll = new Runnable() {
        @Override public void run() {
            if (mode != Mode.BOXING) return;
            if (autoScroll(lastY)) updateBox();
            postDelayed(this, 30);
        }
    };

    FileView(MainActivity host, PaneView pane) {
        super(host);
        this.host = host;
        this.pane = pane;
        setFocusable(true);
        setFocusableInTouchMode(true);
        setDefaultFocusHighlightEnabled(false);
        name.setColor(Ui.TEXT);
        name.setTextSize(sp(12));
        detail.setColor(Ui.DIM);
        detail.setTextSize(sp(11));
        badge.setColor(0xFFFFFFFF);
        badge.setTextAlign(Paint.Align.CENTER);
        badge.setFakeBoldText(true);
    }

    private float sp(float v) { return v * getResources().getDisplayMetrics().scaledDensity; }
    private int dp(float v) { return Ui.dp(getContext(), v); }
    private Tab tab() { return pane.tab(); }
    private Selection selection() { return pane.tab().selection; }

    private int rowIcon() {
        return Math.max(dp(20), Math.min(dp(96), dp(tab().iconDp * 0.4f)));
    }

    /** Recomputes geometry after the contents, size or display settings change. */
    void refresh(boolean revealCursor) {
        Tab t = tab();
        int count = t.selection.items().size();
        int width = Math.max(1, getWidth());
        if (t.grid) {
            int icon = dp(t.iconDp);
            int label = Math.round(sp(18));
            layout = Layout.grid(width, Math.max(icon + dp(16), dp(88)), icon + label + dp(12), dp(6), count);
        } else {
            layout = Layout.list(width, Math.max(dp(28), rowIcon() + dp(8)), count);
        }
        t.scroll = revealCursor && getHeight() > 0
                ? layout.scrollToShow(t.selection.cursor(), t.scroll, getHeight())
                : layout.clampScroll(t.scroll, getHeight());
        hover = -1;
        invalidate();
    }

    @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        refresh(true);
    }

    private void changed() {
        pane.updateStatus();
        invalidate();
    }

    // ---- Drawing

    @Override protected void onDraw(Canvas canvas) {
        canvas.drawColor(Ui.PANEL);
        Tab t = tab();
        List<Entry> items = t.selection.items();
        String message = t.error != null ? t.error : t.loading && items.isEmpty() ? "Loading…"
                : items.isEmpty() ? "This folder is empty" : null;
        if (message != null) {
            String line = TextUtils.ellipsize(message, detail, getWidth() - dp(24), TextUtils.TruncateAt.END)
                    .toString();
            canvas.drawText(line, (getWidth() - detail.measureText(line)) / 2, getHeight() / 2f, detail);
        } else {
            Fs fs = pane.fs();
            int first = Math.max(0, (t.scroll - layout.gap) / (layout.cellHeight + layout.gap)) * layout.columns;
            for (int i = first; i < Math.min(items.size(), layout.count); i++) {
                int top = layout.top(i) - t.scroll;
                if (top > getHeight()) break;
                drawItem(canvas, fs, items.get(i), i, layout.left(i), top);
            }
            drawScrollbar(canvas);
        }
        if (mode == Mode.BOXING) {
            rect.set(Math.min(boxX, lastX), Math.min(boxY - t.scroll, lastY),
                    Math.max(boxX, lastX), Math.max(boxY - t.scroll, lastY));
            fill.setStyle(Paint.Style.FILL);
            fill.setColor(0x334C8DFF);
            canvas.drawRect(rect, fill);
            outline(canvas, rect, Ui.ACCENT, 1);
        }
        if (dropHere) {
            rect.set(dp(2), dp(2), getWidth() - dp(2), getHeight() - dp(2));
            outline(canvas, rect, 0xFF63D68A, 3);
        }
    }

    private void outline(Canvas canvas, RectF r, int color, int widthDp) {
        fill.setStyle(Paint.Style.STROKE);
        fill.setStrokeWidth(dp(widthDp));
        fill.setColor(color);
        canvas.drawRoundRect(r, dp(4), dp(4), fill);
        fill.setStyle(Paint.Style.FILL);
    }

    private void drawItem(Canvas canvas, Fs fs, Entry e, int i, int left, int top) {
        Selection s = selection();
        rect.set(left, top, left + layout.cellWidth, top + layout.cellHeight);
        fill.setStyle(Paint.Style.FILL);
        if (s.isSelected(i)) {
            fill.setColor(Ui.SELECTED);
            canvas.drawRoundRect(rect, dp(4), dp(4), fill);
        } else if (i == hover) {
            fill.setColor(Ui.HOVER);
            canvas.drawRoundRect(rect, dp(4), dp(4), fill);
        }
        if (i == dropIndex) outline(canvas, rect, 0xFF63D68A, 3);
        else if (i == s.cursor()) outline(canvas, rect, isFocused() ? 0xFFFFFFFF : 0xFF596273, isFocused() ? 2 : 1);

        if (tab().grid) {
            int icon = Math.min(dp(tab().iconDp), layout.cellWidth - dp(4));
            int x = left + (layout.cellWidth - icon) / 2;
            drawIcon(canvas, fs, e, x, top + dp(4), icon);
            String label = TextUtils.ellipsize(e.name, name, layout.cellWidth - dp(8),
                    TextUtils.TruncateAt.MIDDLE).toString();
            canvas.drawText(label, left + (layout.cellWidth - name.measureText(label)) / 2,
                    top + layout.cellHeight - dp(7), name);
        } else {
            int icon = rowIcon();
            drawIcon(canvas, fs, e, left + dp(6), top + (layout.cellHeight - icon) / 2, icon);
            float baseline = top + layout.cellHeight / 2f - (name.ascent() + name.descent()) / 2;
            int date = left + layout.cellWidth - dp(DATE_DP);
            int type = date - dp(TYPE_DP);
            int size = type - dp(SIZE_DP);
            int nameX = left + dp(12) + icon;
            column(canvas, e.name, name, nameX, size - nameX - dp(6), baseline, TextUtils.TruncateAt.MIDDLE);
            column(canvas, e.dir ? "" : Format.size(e.size), detail, size, dp(SIZE_DP - 6), baseline,
                    TextUtils.TruncateAt.END);
            column(canvas, Format.type(e), detail, type, dp(TYPE_DP - 6), baseline, TextUtils.TruncateAt.END);
            column(canvas, Format.date(e.modified), detail, date, dp(DATE_DP - 4), baseline,
                    TextUtils.TruncateAt.END);
        }
    }

    private void column(Canvas canvas, String text, TextPaint paint, int x, int width, float baseline,
            TextUtils.TruncateAt cut) {
        if (width <= 0 || text.isEmpty()) return;
        canvas.drawText(TextUtils.ellipsize(text, paint, width, cut).toString(), x, baseline, paint);
    }

    private void drawIcon(Canvas canvas, Fs fs, Entry e, int x, int y, int size) {
        if (!e.dir && fs != null && Format.isImage(e.name)) {
            Bitmap b = host.thumbs().get(fs, PathUtil.join(tab().loc.path, e.name), e, size, host::redraw);
            if (b != null) {
                float scale = (float) size / Math.max(b.getWidth(), b.getHeight());
                float w = b.getWidth() * scale, h = b.getHeight() * scale;
                source.set(0, 0, b.getWidth(), b.getHeight());
                rect.set(x + (size - w) / 2, y + (size - h) / 2, x + (size + w) / 2, y + (size + h) / 2);
                canvas.drawBitmap(b, source, rect, bitmapPaint);
                return;
            }
        }
        fill.setStyle(Paint.Style.FILL);
        float u = size / 20f;
        if (e.dir) {
            fill.setColor(0xFFC99A3C);
            rect.set(x + u, y + 3 * u, x + 9 * u, y + 8 * u);
            canvas.drawRoundRect(rect, u, u, fill);
            fill.setColor(0xFFE9B850);
            rect.set(x + u, y + 5 * u, x + 19 * u, y + 17 * u);
            canvas.drawRoundRect(rect, u, u, fill);
            return;
        }
        String ext = PathUtil.extension(e.name);
        shape.reset();
        shape.moveTo(x + 4 * u, y + u);
        shape.lineTo(x + 12 * u, y + u);
        shape.lineTo(x + 17 * u, y + 6 * u);
        shape.lineTo(x + 17 * u, y + 19 * u);
        shape.lineTo(x + 4 * u, y + 19 * u);
        shape.close();
        fill.setColor(color(e.name, ext));
        canvas.drawPath(shape, fill);
        shape.reset();
        shape.moveTo(x + 12 * u, y + u);
        shape.lineTo(x + 12 * u, y + 6 * u);
        shape.lineTo(x + 17 * u, y + 6 * u);
        shape.close();
        fill.setColor(0x66FFFFFF);
        canvas.drawPath(shape, fill);
        if (size >= dp(40) && !ext.isEmpty() && ext.length() <= 4) {
            badge.setTextSize(4 * u);
            canvas.drawText(ext.toUpperCase(java.util.Locale.ROOT), x + 10.5f * u, y + 14.5f * u, badge);
        }
    }

    private static int color(String name, String ext) {
        if (Format.isArchive(name)) return 0xFFB7672F;
        if (Format.isImage(name)) return 0xFF3C7FB5;
        switch (ext) {
            case "mp4": case "mkv": case "avi": case "mov": case "webm": case "ts": case "m4v":
                return 0xFF7A5AB8;
            case "mp3": case "flac": case "m4a": case "ogg": case "wav": case "aac":
                return 0xFF2F8F7F;
            case "apk":
                return 0xFF4E9A45;
            default:
                return 0xFF687284;
        }
    }

    private void drawScrollbar(Canvas canvas) {
        int content = layout.contentHeight();
        if (content <= getHeight()) return;
        float length = Math.max(dp(24), (float) getHeight() * getHeight() / content);
        float top = (float) tab().scroll / (content - getHeight()) * (getHeight() - length);
        fill.setColor(0x80949BA8);
        rect.set(getWidth() - dp(4), top, getWidth() - dp(1), top + length);
        canvas.drawRoundRect(rect, dp(2), dp(2), fill);
    }

    // ---- Remote and keyboard

    @Override public boolean onKeyDown(int key, KeyEvent event) {
        Selection s = selection();
        switch (key) {
            case KeyEvent.KEYCODE_DPAD_LEFT:
                return move(Layout.LEFT, event);
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                return move(Layout.RIGHT, event);
            case KeyEvent.KEYCODE_DPAD_UP:
                return move(Layout.UP, event);
            case KeyEvent.KEYCODE_DPAD_DOWN:
                return move(Layout.DOWN, event);
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
            case KeyEvent.KEYCODE_BUTTON_A:
                if (event.getRepeatCount() == 0) {
                    okDown = true;
                    okLong = false;
                    postDelayed(longOk, ViewConfiguration.getLongPressTimeout());
                }
                return true;
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
            case KeyEvent.KEYCODE_MEDIA_PLAY:
            case KeyEvent.KEYCODE_MEDIA_PAUSE:
            case KeyEvent.KEYCODE_SPACE:
            case KeyEvent.KEYCODE_INSERT:
                if (event.getRepeatCount() == 0) s.toggle(s.cursor());
                changed();
                return true;
            case KeyEvent.KEYCODE_MENU:
                openMenu(false);
                return true;
            case KeyEvent.KEYCODE_PAGE_UP:
            case KeyEvent.KEYCODE_CHANNEL_UP:
                return page(-1, event);
            case KeyEvent.KEYCODE_PAGE_DOWN:
            case KeyEvent.KEYCODE_CHANNEL_DOWN:
                return page(1, event);
            case KeyEvent.KEYCODE_MOVE_HOME:
                return jump(0, event.isShiftPressed());
            case KeyEvent.KEYCODE_MOVE_END:
                return jump(s.items().size() - 1, event.isShiftPressed());
            case KeyEvent.KEYCODE_DEL:
                pane.up();
                return true;
            case KeyEvent.KEYCODE_FORWARD_DEL:
                host.actions().delete(pane, s.targets(), event.isShiftPressed());
                return true;
            case KeyEvent.KEYCODE_F2:
                host.actions().rename(pane, s.cursorEntry());
                return true;
            case KeyEvent.KEYCODE_F5:
                pane.reload();
                return true;
            case KeyEvent.KEYCODE_A:
                if (event.isCtrlPressed()) {
                    s.selectAll();
                    changed();
                    return true;
                }
                return super.onKeyDown(key, event);
            default:
                return super.onKeyDown(key, event);
        }
    }

    @Override public boolean onKeyUp(int key, KeyEvent event) {
        if (key == KeyEvent.KEYCODE_DPAD_CENTER || key == KeyEvent.KEYCODE_ENTER
                || key == KeyEvent.KEYCODE_NUMPAD_ENTER || key == KeyEvent.KEYCODE_BUTTON_A) {
            removeCallbacks(longOk);
            // Ignore a release whose press happened elsewhere, such as in a dialog.
            if (okDown && !okLong) {
                Selection s = selection();
                if (s.marking()) {
                    s.toggle(s.cursor());
                    changed();
                } else if (s.cursorEntry() != null) {
                    host.actions().open(pane, s.cursorEntry());
                } else {
                    openMenu(true);
                }
            }
            okDown = false;
            return true;
        }
        return super.onKeyUp(key, event);
    }

    private boolean move(int direction, KeyEvent event) {
        Selection s = selection();
        int next = layout.navigate(s.cursor(), direction);
        if (next != Layout.EDGE) return jump(next, event.isShiftPressed());
        if (direction == Layout.LEFT) host.focusSide(pane, 0);
        else if (direction == Layout.RIGHT) host.focusSide(pane, 1);
        else if (direction == Layout.UP) pane.focusToolbar();
        else if (event.getRepeatCount() == 0) host.focusJobBar();
        return true;
    }

    private boolean page(int direction, KeyEvent event) {
        Selection s = selection();
        if (s.items().isEmpty()) return true;
        int rows = Math.max(1, getHeight() / (layout.cellHeight + layout.gap));
        int next = Math.max(0, Math.min(s.items().size() - 1, s.cursor() + direction * rows * layout.columns));
        return jump(next, event.isShiftPressed());
    }

    private boolean jump(int index, boolean extend) {
        selection().moveTo(index, extend);
        tab().scroll = layout.scrollToShow(selection().cursor(), tab().scroll, getHeight());
        changed();
        return true;
    }

    private void openMenu(boolean background) {
        host.actions().menu(pane, background || selection().items().isEmpty());
    }

    /** A right click reported by some TV firmware as the Back key. */
    void contextFromMouse() {
        int i = hover;
        if (i >= 0 && !selection().isSelected(i)) selection().click(i, false, false);
        if (i < 0) selection().clear();
        changed();
        openMenu(i < 0);
    }

    @Override protected void onFocusChanged(boolean gained, int direction, Rect previous) {
        super.onFocusChanged(gained, direction, previous);
        okDown = false;
        removeCallbacks(longOk);
        if (gained) host.setActive(pane);
        invalidate();
    }

    // ---- Mouse (and touch)

    private int indexAt(float x, float y) {
        return tab().error != null ? -1 : layout.indexAt((int) x, (int) y + tab().scroll);
    }

    /** In details view only the icon and name drag a file; the rest of a row starts a box. */
    private boolean onHandle(int i, float x) {
        if (tab().grid) return true;
        Entry e = selection().items().get(i);
        int columns = dp(SIZE_DP + TYPE_DP + DATE_DP);
        float end = dp(12) + rowIcon() + Math.min(name.measureText(e.name), layout.cellWidth - columns);
        return x <= end + dp(6);
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        float x = event.getX(), y = event.getY();
        int meta = event.getMetaState() | host.metaState();
        boolean ctrl = (meta & KeyEvent.META_CTRL_ON) != 0;
        boolean shift = (meta & KeyEvent.META_SHIFT_ON) != 0;
        Selection s = selection();
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                requestFocus();
                host.setActive(pane);
                downX = lastX = x;
                downY = lastY = y;
                downIndex = indexAt(x, y);
                if ((event.getButtonState() & MotionEvent.BUTTON_SECONDARY) != 0) {
                    mode = Mode.IDLE;
                    hover = downIndex;
                    contextFromMouse();
                    return true;
                }
                mode = (event.getButtonState() & MotionEvent.BUTTON_TERTIARY) != 0 ? Mode.IDLE : Mode.PRESSED;
                boxX = (int) x;
                boxY = (int) y + tab().scroll;
                return true;
            }
            case MotionEvent.ACTION_MOVE: {
                lastX = x;
                lastY = y;
                if (mode == Mode.PRESSED) {
                    int slop = ViewConfiguration.get(getContext()).getScaledTouchSlop();
                    if (Math.hypot(x - downX, y - downY) < slop) return true;
                    if (downIndex >= 0 && downIndex < s.items().size()
                            && (s.isSelected(downIndex) || onHandle(downIndex, downX))) {
                        if (!s.isSelected(downIndex)) s.click(downIndex, ctrl, false);
                        mode = Mode.DRAGGING;
                        changed();
                        host.dragStart(pane, event.getRawX(), event.getRawY());
                    } else {
                        mode = Mode.BOXING;
                        boxBase = ctrl || shift ? s.snapshot() : new java.util.LinkedHashSet<>();
                        updateBox();
                        post(boxScroll);
                    }
                } else if (mode == Mode.DRAGGING) {
                    host.dragMove(event.getRawX(), event.getRawY(), meta);
                } else if (mode == Mode.BOXING) {
                    updateBox();
                }
                return true;
            }
            case MotionEvent.ACTION_UP: {
                Mode was = mode;
                mode = Mode.IDLE;
                if (was == Mode.PRESSED) click(downIndex, ctrl, shift);
                else if (was == Mode.DRAGGING) host.dragEnd(event.getRawX(), event.getRawY(), meta);
                else if (was == Mode.BOXING) changed();
                return true;
            }
            case MotionEvent.ACTION_CANCEL:
                if (mode == Mode.DRAGGING) host.dragCancel();
                mode = Mode.IDLE;
                invalidate();
                return true;
            default:
                return true;
        }
    }

    private void click(int i, boolean ctrl, boolean shift) {
        Selection s = selection();
        if (i < 0 || i >= s.items().size()) {
            if (!ctrl && !shift) s.clear();
            lastClickName = null;
            changed();
            return;
        }
        s.click(i, ctrl, shift);
        changed();
        Entry e = s.items().get(i);
        long now = android.os.SystemClock.uptimeMillis();
        if (!ctrl && !shift && e.name.equals(lastClickName)
                && now - lastClickTime <= ViewConfiguration.getDoubleTapTimeout() + 100) {
            lastClickName = null;
            host.actions().open(pane, e);
        } else {
            lastClickName = e.name;
            lastClickTime = now;
        }
    }

    private void updateBox() {
        int currentY = (int) Math.max(0, Math.min(getHeight(), lastY)) + tab().scroll;
        selection().box(boxBase, layout.intersecting(boxX, boxY, (int) lastX, currentY));
        changed();
    }

    /** Scrolls when the pointer is near the top or bottom edge. */
    boolean autoScroll(float y) {
        int edge = dp(28);
        int step = 0;
        if (y < edge) step = -(int) Math.min(dp(24), (edge - y) / 2 + dp(3));
        else if (y > getHeight() - edge) step = (int) Math.min(dp(24), (y - getHeight() + edge) / 2 + dp(3));
        if (step == 0) return false;
        int before = tab().scroll;
        tab().scroll = layout.clampScroll(before + step, getHeight());
        if (tab().scroll == before) return false;
        invalidate();
        return true;
    }

    @Override public boolean onGenericMotionEvent(MotionEvent event) {
        if (event.isFromSource(InputDevice.SOURCE_CLASS_POINTER)
                && event.getActionMasked() == MotionEvent.ACTION_SCROLL) {
            float v = event.getAxisValue(MotionEvent.AXIS_VSCROLL);
            if (((event.getMetaState() | host.metaState()) & KeyEvent.META_CTRL_ON) != 0) {
                wheel += v;
                if (Math.abs(wheel) >= 1) {
                    pane.resize(wheel > 0 ? 1 : -1);
                    wheel = 0;
                }
            } else {
                tab().scroll = layout.clampScroll(tab().scroll - Math.round(v * dp(64)), getHeight());
                if (mode == Mode.BOXING) updateBox();
                hover = indexAt(event.getX(), event.getY());
                invalidate();
            }
            return true;
        }
        return super.onGenericMotionEvent(event);
    }

    @Override public boolean onHoverEvent(MotionEvent event) {
        int i = event.getActionMasked() == MotionEvent.ACTION_HOVER_EXIT ? -1
                : indexAt(event.getX(), event.getY());
        if (i != hover) {
            hover = i;
            invalidate();
        }
        return true;
    }

    // ---- Being a drop target

    /** The folder item under a point, or -1. */
    int folderAt(float x, float y) {
        int i = indexAt(x, y);
        return i >= 0 && i < selection().items().size() && selection().items().get(i).dir ? i : -1;
    }

    void showDrop(int folder, boolean here) {
        if (dropIndex != folder || dropHere != here) {
            dropIndex = folder;
            dropHere = here;
            invalidate();
        }
    }
}
