package app.tvfiles.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.SystemClock;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import app.tvfiles.App;
import app.tvfiles.core.Compare;
import app.tvfiles.core.Entry;
import app.tvfiles.core.Format;
import app.tvfiles.core.Layout;
import app.tvfiles.core.Loc;
import app.tvfiles.core.Selection;
import app.tvfiles.core.Usage;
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
    private final IconPainter icons;
    private final TextPaint name = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint detail = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint tag = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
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
        icons = new IconPainter(host);
        setFocusable(true);
        setFocusableInTouchMode(true);
        setDefaultFocusHighlightEnabled(false);
        name.setColor(Ui.TEXT);
        name.setTextSize(sp(12));
        detail.setColor(Ui.DIM);
        detail.setTextSize(sp(11));
        tag.setColor(0xFFFFFFFF);
        tag.setTextSize(sp(9));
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
            int label = Math.round(sp(18)) + sizeLine();
            // The line of sizes needs wider cells.
            layout = Layout.grid(width, Math.max(icon + dp(16), dp(sizeLine() > 0 ? 124 : 88)),
                    icon + label + dp(12), dp(6), count);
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

    /** The height under each name in icon view for its size, or 0 while sizes are off. */
    private int sizeLine() {
        return App.get().settings().folderSizes() ? Math.round(sp(14)) : 0;
    }

    void reveal(int index) {
        tab().scroll = layout.scrollToShow(index, tab().scroll, getHeight());
        invalidate();
    }

    /** The size of the picture that follows the pointer: as shown in icons, larger than a row. */
    private int dragIconSize() {
        return tab().grid ? Math.max(dp(48), Math.min(dp(96), dp(tab().iconDp))) : dp(56);
    }

    /** Where an item's name is drawn, for typing a new one over it. */
    Rect nameRect(int i) {
        int left = layout.left(i);
        int top = layout.top(i) - tab().scroll;
        if (tab().grid) {
            int bottom = top + layout.cellHeight - sizeLine();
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
            // Explanations of network problems run to several lines.
            int width = Math.max(1, getWidth() - dp(32));
            StaticLayout text = StaticLayout.Builder.obtain(message, 0, message.length(), detail, width)
                    .setAlignment(android.text.Layout.Alignment.ALIGN_CENTER)
                    .build();
            canvas.save();
            canvas.translate(dp(16), Math.max(dp(8), (getHeight() - text.getHeight()) / 2f));
            text.draw(canvas);
            canvas.restore();
        } else {
            Set<Loc> cut = App.get().clipboardIsCut() && !App.get().clipboard().isEmpty()
                    ? new HashSet<>(App.get().clipboard()) : null;
            Columns c = columns();
            int first = Math.max(0, (t.scroll - layout.gap) / (layout.cellHeight + layout.gap)) * layout.columns;
            for (int i = first; i < Math.min(items.size(), layout.count); i++) {
                int top = layout.top(i) - t.scroll;
                if (top > getHeight()) break;
                Entry e = items.get(i);
                Compare.State mark = host.compare().state(pane, e);
                // Items waiting to be moved are faded, as are those compare mode finds alike.
                boolean faded = cut != null && cut.contains(e.at(t.loc))
                        || mark == Compare.State.SAME && !t.selection.isSelected(i);
                if (faded) {
                    canvas.saveLayerAlpha(layout.left(i), top, layout.left(i) + layout.cellWidth,
                            top + layout.cellHeight, 110);
                }
                drawItem(canvas, c, e, i, layout.left(i), top, mark);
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

    private static String word(Compare.State mark) {
        switch (mark) {
            case ONLY_HERE: return "Only here";
            case NEWER: return "Newer";
            case OLDER: return "Older";
            case DIFFERENT: return "Size differs";
            case FOLDER_DIFFERS: return "Differs inside";
            case CHECKING: return "Checking…";
            case UNKNOWN: return "Not checked";
            default: return "Same";
        }
    }

    private static int markColor(Compare.State mark) {
        switch (mark) {
            case ONLY_HERE: return 0xFF2E8B57;
            case NEWER: return 0xFF2F66C8;
            case OLDER: return 0xFF8A6D3B;
            case DIFFERENT: case FOLDER_DIFFERS: return 0xFFC0582B;
            default: return 0xFF4A5264;
        }
    }

    /** The coloured tag in the corner of an icon in compare mode. */
    private void tag(Canvas canvas, Compare.State mark, int left, int top) {
        if (mark == Compare.State.SAME) return;
        String text = word(mark);
        float width = Math.min(layout.cellWidth - dp(30), tag.measureText(text) + dp(8));
        float right = left + layout.cellWidth - dp(2);
        rect.set(right - width, top + dp(2), right, top + dp(17));
        fill.setStyle(Paint.Style.FILL);
        fill.setColor(markColor(mark));
        canvas.drawRoundRect(rect, dp(3), dp(3), fill);
        String shown = TextUtils.ellipsize(text, tag, width - dp(6), TextUtils.TruncateAt.END).toString();
        float baseline = rect.centerY() - (tag.ascent() + tag.descent()) / 2;
        canvas.drawText(shown, rect.centerX() - tag.measureText(shown) / 2, baseline, tag);
    }

    private void drawItem(Canvas canvas, Columns c, Entry e, int i, int left, int top,
            Compare.State mark) {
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
                    top + layout.cellHeight - dp(7) - sizeLine(), name);
            if (sizeLine() > 0) {
                Usage.Folder f = PaneView.measured(tab(), e);
                String size = !e.dir ? Format.size(e.size) : e.link ? "Link"
                        : f == null ? "Measuring…" : Format.folder(f);
                size = TextUtils.ellipsize(size, detail, layout.cellWidth - dp(4),
                        TextUtils.TruncateAt.START).toString();
                canvas.drawText(size, left + (layout.cellWidth - detail.measureText(size)) / 2,
                        top + layout.cellHeight - dp(6), detail);
            }
            if (mark != null) tag(canvas, mark, left, top);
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
            Usage.Folder f = PaneView.measured(tab(), e);
            String size = !e.dir ? Format.size(e.size) : f != null
                    ? Format.size(f.bytes) + (f.unreadable > 0 ? "+" : "")
                    : sizeLine() > 0 && !e.link ? "…" : "";
            column(canvas, size, detail, c.size, c.type - c.size - dp(6), baseline, TextUtils.TruncateAt.END);
            if (mark != null) {
                if (mark != Compare.State.SAME) {
                    fill.setColor(markColor(mark));
                    canvas.drawRect(left, top + dp(3), left + dp(3), top + layout.cellHeight - dp(3), fill);
                }
                // The mark takes the place of the type while comparing.
                int plain = detail.getColor();
                if (mark != Compare.State.SAME) detail.setColor(lighten(markColor(mark)));
                column(canvas, word(mark), detail, c.type, c.date - c.type - dp(6), baseline,
                        TextUtils.TruncateAt.END);
                detail.setColor(plain);
            } else {
                column(canvas, c.places ? (e.note == null ? "" : e.note)
                                : f != null ? Format.items(f.items()) : Format.type(e), detail, c.type,
                        c.date - c.type - dp(6), baseline,
                        c.places ? TextUtils.TruncateAt.START : TextUtils.TruncateAt.END);
            }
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

    /** Halfway to white, so that a mark's colour can be read as text. */
    private static int lighten(int color) {
        return 0xFF000000 | ((color >> 1) & 0x7F7F7F) + 0x7F7F7F;
    }

    private void column(Canvas canvas, String text, TextPaint paint, int x, int width, float baseline,
            TextUtils.TruncateAt cut) {
        if (width <= 0 || text.isEmpty()) return;
        canvas.drawText(TextUtils.ellipsize(text, paint, width, cut).toString(), x, baseline, paint);
    }

    private void drawIcon(Canvas canvas, Entry e, int x, int y, int size) {
        icons.draw(canvas, e, e.at(tab().loc), host.thumbs(), host::redraw, x, y, size);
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
                        host.dragStart(pane, s.items().get(downIndex), dragIconSize(),
                                event.getRawX(), event.getRawY(), meta);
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
