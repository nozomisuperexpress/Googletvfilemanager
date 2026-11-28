package app.tvfiles.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.SystemClock;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import app.tvfiles.App;
import app.tvfiles.core.Entry;
import app.tvfiles.core.Format;
import app.tvfiles.core.Fs;
import app.tvfiles.core.Layout;
import app.tvfiles.core.Loc;
import app.tvfiles.core.PathUtil;
import app.tvfiles.core.Selection;
import app.tvfiles.core.Virtual;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Draws one folder as icons or details and handles remote, keyboard and mouse input,
 * including checkboxes, box selection and the start of drag and drop.
 */
final class FileView extends View {
    static final int EMPTY = 0, CHECKED = 1, PARTLY = 2;

    private enum Mode { IDLE, PRESSED, DRAGGING, BOXING, CHECK, RIGHT, MIDDLE }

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
    private long holdStart;
    private float wheel;
    private final StringBuilder typed = new StringBuilder();
    private long typedAt;

    /** OK, or the mouse button, has been held long enough to open the actions menu. */
    private final Runnable held = this::held;

    private void held() {
        if (holdStart == 0) return;
        holdStart = 0;
        invalidate();
        if (okDown) {
            okLong = true;
        } else {
            mode = Mode.IDLE;
            selection().context(downIndex);
            changed();
        }
        host.actions().menu(pane, selection().cursorEntry() == null, false);
    }

    /** Clearing waits a moment, because pressing a button first reports that the pointer left. */
    private final Runnable clearHover = () -> {
        hover = -1;
        invalidate();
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

    private Columns columns() { return Columns.of(getContext(), tab(), getWidth()); }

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
        pane.placeEditor();
        invalidate();
    }

    void reveal(int index) {
        tab().scroll = layout.scrollToShow(index, tab().scroll, getHeight());
        invalidate();
    }

    /** Where an item's name is drawn, for typing a new one over it. */
    Rect nameRect(int i) {
        int left = layout.left(i);
        int top = layout.top(i) - tab().scroll;
        if (tab().grid) {
            int bottom = top + layout.cellHeight;
            return new Rect(left, bottom - dp(26), left + layout.cellWidth, bottom);
        }
        Columns c = columns();
        int from = c.check + rowIcon() + dp(4);
        int middle = top + layout.cellHeight / 2;
        return new Rect(from, middle - dp(13), Math.max(from + dp(60), c.size - dp(4)), middle + dp(13));
    }

    /** The middle of an item on the screen, for menus opened from the keyboard. */
    int[] screenPoint(int i) {
        int[] at = new int[2];
        getLocationOnScreen(at);
        if (i >= 0 && i < layout.count) {
            at[0] += layout.left(i) + Math.min(layout.cellWidth / 2, dp(60));
            at[1] += Math.max(0, Math.min(getHeight(), layout.top(i) - tab().scroll + layout.cellHeight / 2));
        } else {
            at[0] += dp(40);
            at[1] += dp(30);
        }
        return at;
    }

    @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        post(() -> refresh(true));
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
        boolean search = Virtual.isSearch(t.loc);
        String message = t.error != null ? t.error
                : !items.isEmpty() ? null
                : t.loading ? (search ? "Searching…" : "Loading…")
                : search ? "Nothing found"
                : Virtual.isTrash(t.loc) ? "The trash is empty" : "This folder is empty";
        if (message != null) {
            String line = TextUtils.ellipsize(message, detail, getWidth() - dp(24), TextUtils.TruncateAt.END)
                    .toString();
            canvas.drawText(line, (getWidth() - detail.measureText(line)) / 2, getHeight() / 2f, detail);
        } else {
            Set<Loc> cut = App.get().clipboardIsCut() && !App.get().clipboard().isEmpty()
                    ? new HashSet<>(App.get().clipboard()) : null;
            Columns c = columns();
            int first = Math.max(0, (t.scroll - layout.gap) / (layout.cellHeight + layout.gap)) * layout.columns;
            for (int i = first; i < Math.min(items.size(), layout.count); i++) {
                int top = layout.top(i) - t.scroll;
                if (top > getHeight()) break;
                Entry e = items.get(i);
                // Items waiting to be moved are faded.
                boolean faded = cut != null && cut.contains(e.at(t.loc));
                if (faded) canvas.saveLayerAlpha(0, top, getWidth(), top + layout.cellHeight, 110);
                drawItem(canvas, c, e, i, layout.left(i), top);
                if (faded) canvas.restore();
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
            outline(canvas, rect, Ui.DROP, 3);
        }
    }

    private void outline(Canvas canvas, RectF r, int color, int widthDp) {
        fill.setStyle(Paint.Style.STROKE);
        fill.setStrokeWidth(dp(widthDp));
        fill.setColor(color);
        canvas.drawRoundRect(r, dp(4), dp(4), fill);
        fill.setStyle(Paint.Style.FILL);
    }

    /** Draws a checkbox centred on a point. */
    static void checkbox(Context c, Canvas canvas, Paint paint, float x, float y, int state) {
        float half = Ui.dp(c, 7);
        float r = Ui.dp(c, 3);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(state == EMPTY ? 0xCC0E1013 : Ui.ACCENT);
        canvas.drawRoundRect(x - half, y - half, x + half, y + half, r, r, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(Ui.dp(c, 1.3f));
        paint.setColor(state == EMPTY ? 0xFFB4BAC6 : 0xFFFFFFFF);
        if (state == EMPTY) {
            canvas.drawRoundRect(x - half, y - half, x + half, y + half, r, r, paint);
        } else if (state == PARTLY) {
            canvas.drawLine(x - half * 0.55f, y, x + half * 0.55f, y, paint);
        } else {
            paint.setStrokeWidth(Ui.dp(c, 1.8f));
            canvas.drawLine(x - half * 0.6f, y, x - half * 0.15f, y + half * 0.45f, paint);
            canvas.drawLine(x - half * 0.15f, y + half * 0.45f, x + half * 0.65f, y - half * 0.45f, paint);
        }
        paint.setStyle(Paint.Style.FILL);
    }

    private void drawItem(Canvas canvas, Columns c, Entry e, int i, int left, int top) {
        Selection s = selection();
        boolean selected = s.isSelected(i);
        rect.set(left, top, left + layout.cellWidth, top + layout.cellHeight);
        fill.setStyle(Paint.Style.FILL);
        if (selected) {
            fill.setColor(Ui.SELECTED);
            canvas.drawRoundRect(rect, dp(4), dp(4), fill);
        } else if (i == hover) {
            fill.setColor(Ui.HOVER);
            canvas.drawRoundRect(rect, dp(4), dp(4), fill);
        }
        if (i == dropIndex) outline(canvas, rect, Ui.DROP, 3);
        else if (i == s.cursor()) outline(canvas, rect, isFocused() ? 0xFFFFFFFF : 0xFF596273, isFocused() ? 2 : 1);

        if (tab().grid) {
            int icon = Math.min(dp(tab().iconDp), layout.cellWidth - dp(4));
            int x = left + (layout.cellWidth - icon) / 2;
            drawIcon(canvas, e, x, top + dp(4), icon);
            String label = TextUtils.ellipsize(e.title(), name, layout.cellWidth - dp(8),
                    TextUtils.TruncateAt.MIDDLE).toString();
            canvas.drawText(label, left + (layout.cellWidth - name.measureText(label)) / 2,
                    top + layout.cellHeight - dp(7), name);
            if (selected || i == hover) {
                checkbox(getContext(), canvas, fill, left + dp(12), top + dp(12), selected ? CHECKED : EMPTY);
            }
        } else {
            checkbox(getContext(), canvas, fill, c.check / 2f, top + layout.cellHeight / 2f,
                    selected ? CHECKED : EMPTY);
            int icon = rowIcon();
            drawIcon(canvas, e, c.check, top + (layout.cellHeight - icon) / 2, icon);
            float baseline = top + layout.cellHeight / 2f - (name.ascent() + name.descent()) / 2;
            int nameX = c.check + icon + dp(6);
            column(canvas, e.title(), name, nameX, c.size - nameX - dp(6), baseline, TextUtils.TruncateAt.MIDDLE);
            column(canvas, e.dir ? "" : Format.size(e.size), detail, c.size, c.type - c.size - dp(6), baseline,
                    TextUtils.TruncateAt.END);
            column(canvas, c.places ? (e.note == null ? "" : e.note) : Format.type(e), detail, c.type,
                    c.date - c.type - dp(6), baseline,
                    c.places ? TextUtils.TruncateAt.START : TextUtils.TruncateAt.END);
            column(canvas, Format.date(e.modified), detail, c.date, c.width - c.date - dp(4), baseline,
                    TextUtils.TruncateAt.END);
        }
        // A bar fills along the item while OK or the button is held.
        if (holdStart != 0 && i == (okDown ? s.cursor() : downIndex)) {
            long elapsed = SystemClock.uptimeMillis() - holdStart;
            if (elapsed > 250) {
                float part = Math.min(1f, (float) elapsed / App.get().settings().holdMillis());
                fill.setColor(0xFFFFFFFF);
                canvas.drawRect(left + dp(4), top + layout.cellHeight - dp(4),
                        left + dp(4) + (layout.cellWidth - dp(8)) * part, top + layout.cellHeight - dp(1), fill);
            }
            postInvalidateOnAnimation();
        }
    }

    private void column(Canvas canvas, String text, TextPaint paint, int x, int width, float baseline,
            TextUtils.TruncateAt cut) {
        if (width <= 0 || text.isEmpty()) return;
        canvas.drawText(TextUtils.ellipsize(text, paint, width, cut).toString(), x, baseline, paint);
    }

    private void drawIcon(Canvas canvas, Entry e, int x, int y, int size) {
        if (!e.dir && Format.isImage(e.title())) {
            Loc at = e.at(tab().loc);
            Fs fs = App.get().places().fs(at.fs);
            Bitmap b = fs == null ? null : host.thumbs().get(fs, at.path, e, size, host::redraw);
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
        String ext = PathUtil.extension(e.title());
        shape.reset();
        shape.moveTo(x + 4 * u, y + u);
        shape.lineTo(x + 12 * u, y + u);
        shape.lineTo(x + 17 * u, y + 6 * u);
        shape.lineTo(x + 17 * u, y + 19 * u);
        shape.lineTo(x + 4 * u, y + 19 * u);
        shape.close();
        fill.setColor(color(e.title(), ext));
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
            canvas.drawText(ext.toUpperCase(Locale.ROOT), x + 10.5f * u, y + 14.5f * u, badge);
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

    private void startHold() {
        holdStart = SystemClock.uptimeMillis();
        postDelayed(held, App.get().settings().holdMillis());
        invalidate();
    }

    private void stopHold() {
        removeCallbacks(held);
        if (holdStart != 0) {
            holdStart = 0;
            invalidate();
        }
    }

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
                    startHold();
                }
                return true;
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
            case KeyEvent.KEYCODE_MEDIA_PLAY:
            case KeyEvent.KEYCODE_MEDIA_PAUSE:
            case KeyEvent.KEYCODE_INSERT:
                if (event.getRepeatCount() == 0) s.toggle(s.cursor());
                changed();
                return true;
            case KeyEvent.KEYCODE_SPACE:
                // A space typed while jumping to a name is part of the name.
                if (typed.length() > 0 && SystemClock.uptimeMillis() - typedAt < 1000) return type(' ');
                if (event.getRepeatCount() == 0) s.toggle(s.cursor());
                changed();
                return true;
            case KeyEvent.KEYCODE_MENU:
                if (s.cursorEntry() != null) {
                    if (!s.marking() && !s.isSelected(s.cursor()) && s.count() > 0) s.context(s.cursor());
                    changed();
                }
                host.actions().menu(pane, s.cursorEntry() == null, false);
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
            default:
                int c = event.getUnicodeChar();
                if (c > 32 && !event.isCtrlPressed() && !event.isAltPressed() && !event.isMetaPressed()) {
                    return type((char) c);
                }
                return super.onKeyDown(key, event);
        }
    }

    /** Jumps to the next name starting with what has been typed. */
    private boolean type(char c) {
        long now = SystemClock.uptimeMillis();
        if (now - typedAt > 1000) typed.setLength(0);
        typedAt = now;
        typed.append(Character.toLowerCase(c));
        String wanted = typed.toString();
        // Pressing one letter repeatedly steps through the names that start with it.
        boolean repeated = true;
        for (int i = 1; i < wanted.length(); i++) repeated &= wanted.charAt(i) == wanted.charAt(0);
        if (repeated) wanted = wanted.substring(0, 1);
        Selection s = selection();
        int n = s.items().size();
        if (n == 0) return true;
        int from = Math.max(0, s.cursor()) + (wanted.length() == 1 ? 1 : 0);
        for (int k = 0; k < n; k++) {
            int i = (from + k) % n;
            if (s.items().get(i).title().toLowerCase(Locale.ROOT).startsWith(wanted)) {
                s.context(i);
                reveal(i);
                changed();
                break;
            }
        }
        return true;
    }

    @Override public boolean onKeyUp(int key, KeyEvent event) {
        if (Ui.isOk(key)) {
            stopHold();
            // Ignore a release whose press happened elsewhere, such as in a dialog.
            if (okDown && !okLong) {
                Selection s = selection();
                boolean keyboard = key == KeyEvent.KEYCODE_ENTER || key == KeyEvent.KEYCODE_NUMPAD_ENTER;
                if (s.marking() && !keyboard) {
                    s.toggle(s.cursor());
                    changed();
                } else if (s.cursorEntry() != null) {
                    host.actions().open(pane, s.cursorEntry());
                } else {
                    host.actions().menu(pane, true, false);
                }
            }
            okDown = false;
            return true;
        }
        return super.onKeyUp(key, event);
    }

    private boolean move(int direction, KeyEvent event) {
        Selection s = selection();
        stopHold();
        okDown = false;
        int next = layout.navigate(s.cursor(), direction);
        if (next != Layout.EDGE) return jump(next, event.isShiftPressed());
        if (direction == Layout.LEFT) host.focusLeft(pane);
        else if (direction == Layout.RIGHT) host.focusRight(pane);
        else if (direction == Layout.UP) pane.focusToolbar();
        else if (event.getRepeatCount() == 0) host.focusBottomBar();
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

    /** A right click, whether reported as a button or, by some TV firmware, as the Back key. */
    void contextAt(float rawX, float rawY) {
        int[] at = new int[2];
        getLocationOnScreen(at);
        context(indexAt(rawX - at[0], rawY - at[1]), rawX, rawY);
    }

    private void context(int i, float rawX, float rawY) {
        requestFocus();
        selection().context(i);
        changed();
        host.actions().popupMenu(pane, i < 0, rawX, rawY);
    }

    @Override protected void onFocusChanged(boolean gained, int direction, Rect previous) {
        super.onFocusChanged(gained, direction, previous);
        okDown = false;
        stopHold();
        if (gained) host.setActive(pane);
        invalidate();
    }

    // ---- Mouse (and touch)

    private int indexAt(float x, float y) {
        if (tab().error != null || x < 0 || y < 0 || x >= getWidth() || y >= getHeight()) return -1;
        int i = layout.indexAt((int) x, (int) y + tab().scroll);
        return i < selection().items().size() ? i : -1;
    }

    /** Whether a point is on the checkbox of an item. */
    private boolean onCheckbox(int i, float x, float y) {
        if (i < 0) return false;
        if (!tab().grid) return x < columns().check;
        // In icon view the box only exists once it can be seen.
        if (i != hover && !selection().isSelected(i)) return false;
        return x - layout.left(i) < dp(28) && y + tab().scroll - layout.top(i) < dp(28);
    }

    /** In details view only the icon and name drag a file; the rest of a row starts a box. */
    private boolean onHandle(int i, float x) {
        if (tab().grid) return true;
        Entry e = selection().items().get(i);
        Columns c = columns();
        int start = c.check + rowIcon() + dp(6);
        float end = start + Math.min(name.measureText(e.title()), c.size - start);
        return x >= c.check && x <= end + dp(6);
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        float x = event.getX(), y = event.getY();
        int meta = event.getMetaState() | host.metaState();
        boolean ctrl = (meta & KeyEvent.META_CTRL_ON) != 0;
        boolean shift = (meta & KeyEvent.META_SHIFT_ON) != 0;
        Selection s = selection();
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                removeCallbacks(clearHover);
                requestFocus();
                host.setActive(pane);
                downX = lastX = x;
                downY = lastY = y;
                downIndex = indexAt(x, y);
                boxX = (int) x;
                boxY = (int) y + tab().scroll;
                if ((event.getButtonState() & MotionEvent.BUTTON_SECONDARY) != 0) {
                    mode = Mode.RIGHT;
                } else if ((event.getButtonState() & MotionEvent.BUTTON_TERTIARY) != 0) {
                    mode = Mode.MIDDLE;
                } else if (onCheckbox(downIndex, x, y)) {
                    mode = Mode.CHECK;
                } else {
                    mode = Mode.PRESSED;
                    if (downIndex >= 0) startHold();
                }
                return true;
            }
            case MotionEvent.ACTION_MOVE: {
                lastX = x;
                lastY = y;
                if (mode == Mode.PRESSED) {
                    int slop = ViewConfiguration.get(getContext()).getScaledTouchSlop();
                    if (Math.hypot(x - downX, y - downY) < slop) return true;
                    stopHold();
                    if (downIndex >= 0 && downIndex < s.items().size()
                            && (s.isSelected(downIndex) || onHandle(downIndex, downX))) {
                        if (!s.isSelected(downIndex)) s.click(downIndex, ctrl, false);
                        mode = Mode.DRAGGING;
                        hover = -1;
                        changed();
                        host.dragStart(pane, event.getRawX(), event.getRawY(), meta);
                    } else {
                        mode = Mode.BOXING;
                        boxBase = ctrl || shift ? s.snapshot() : new LinkedHashSet<>();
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
                stopHold();
                Mode was = mode;
                mode = Mode.IDLE;
                if (was == Mode.PRESSED) {
                    click(downIndex, ctrl, shift);
                } else if (was == Mode.DRAGGING) {
                    host.dragEnd(event.getRawX(), event.getRawY(), meta);
                } else if (was == Mode.BOXING) {
                    changed();
                } else if (was == Mode.CHECK) {
                    if (downIndex >= 0 && indexAt(x, y) == downIndex) {
                        if (shift) s.click(downIndex, true, true);
                        else s.toggle(downIndex);
                        changed();
                    }
                } else if (was == Mode.RIGHT) {
                    context(downIndex, event.getRawX(), event.getRawY());
                } else if (was == Mode.MIDDLE) {
                    if (downIndex >= 0 && downIndex < s.items().size() && s.items().get(downIndex).dir) {
                        pane.newTab(s.items().get(downIndex).at(tab().loc));
                    }
                }
                return true;
            }
            case MotionEvent.ACTION_CANCEL:
                stopHold();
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
        long now = SystemClock.uptimeMillis();
        if (!ctrl && !shift && e.name.equals(lastClickName)
                && now - lastClickTime <= ViewConfiguration.getDoubleTapTimeout() + 150) {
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
        pane.placeEditor();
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
                pane.placeEditor();
                invalidate();
            }
            return true;
        }
        return super.onGenericMotionEvent(event);
    }

    @Override public boolean onHoverEvent(MotionEvent event) {
        removeCallbacks(clearHover);
        if (event.getActionMasked() == MotionEvent.ACTION_HOVER_EXIT) {
            postDelayed(clearHover, 100);
            return true;
        }
        int i = indexAt(event.getX(), event.getY());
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
        return i >= 0 && selection().items().get(i).dir ? i : -1;
    }

    void showDrop(int folder, boolean here) {
        if (dropIndex != folder || dropHere != here) {
            dropIndex = folder;
            dropHere = here;
            invalidate();
        }
    }
}
