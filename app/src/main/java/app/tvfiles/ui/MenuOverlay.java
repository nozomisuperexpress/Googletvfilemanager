package app.tvfiles.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;
import java.util.ArrayList;
import java.util.List;

/** Desktop-style popup menus, drawn over the screen at the mouse pointer. */
final class MenuOverlay extends FrameLayout {
    private static final int ROW = 28;
    private static final int RULE = 7;

    private final List<Panel> panels = new ArrayList<>();
    private int active;
    private View previousFocus;
    private boolean okDown;

    MenuOverlay(Context context) {
        super(context);
        setFocusable(true);
        setFocusableInTouchMode(true);
        setDefaultFocusHighlightEnabled(false);
        setVisibility(GONE);
    }

    boolean isOpen() { return getVisibility() == VISIBLE; }

    /** Opens at a position on the screen. From the keyboard, the first item starts highlighted. */
    void show(MenuList menu, float rawX, float rawY, boolean fromKeys) {
        if (!isOpen()) previousFocus = getRootView().findFocus();
        removeAllViews();
        panels.clear();
        okDown = false;
        setVisibility(VISIBLE);
        int[] at = new int[2];
        getLocationOnScreen(at);
        Panel panel = new Panel(menu);
        add(panel, rawX - at[0], rawY - at[1], rawX - at[0]);
        active = 0;
        if (fromKeys) panel.step(1);
        requestFocus();
    }

    /** Places a panel with its corner at (x, y), flipping to end at flipX if it doesn't fit. */
    private void add(Panel panel, float x, float y, float flipX) {
        int width = panel.wantedWidth();
        int height = Math.min(panel.wantedHeight(), getHeight() > 0 ? getHeight() : panel.wantedHeight());
        float left = x, top = y;
        if (getWidth() > 0 && left + width > getWidth()) left = Math.max(0, flipX - width);
        if (getHeight() > 0 && top + height > getHeight()) top = Math.max(0, getHeight() - height);
        LayoutParams p = new LayoutParams(width, height);
        p.leftMargin = Math.round(Math.max(0, left));
        p.topMargin = Math.round(Math.max(0, top));
        panel.x0 = p.leftMargin;
        panel.y0 = p.topMargin;
        panel.w = width;
        panel.h = height;
        panels.add(panel);
        addView(panel, p);
    }

    void close() {
        if (!isOpen()) return;
        for (Panel p : panels) p.removeCallbacks(p.follow);
        setVisibility(GONE);
        removeAllViews();
        panels.clear();
        View back = previousFocus;
        previousFocus = null;
        if (back != null && back.isAttachedToWindow()) back.requestFocus();
    }

    private void closeBelow(int level) {
        while (panels.size() > level + 1) {
            Panel p = panels.remove(panels.size() - 1);
            p.removeCallbacks(p.follow);
            removeView(p);
        }
        active = Math.min(active, panels.size() - 1);
    }

    private void openSub(Panel parent, int index, boolean fromKeys) {
        int level = panels.indexOf(parent);
        if (level < 0) return;
        closeBelow(level);
        MenuList.Item item = parent.menu.items.get(index);
        if (item.sub == null || !item.enabled) return;
        Panel child = new Panel(item.sub);
        child.parentRow = index;
        add(child, parent.x0 + parent.w - Ui.dp(getContext(), 3), parent.y0 + parent.rowTop(index) - parent.scroll,
                parent.x0 + Ui.dp(getContext(), 3));
        if (fromKeys) {
            active = panels.size() - 1;
            child.step(1);
        }
    }

    private void activate(Panel panel, int index, boolean fromKeys) {
        MenuList.Item item = panel.menu.items.get(index);
        if (item.divider || !item.enabled) return;
        if (item.sub != null) {
            openSub(panel, index, fromKeys);
        } else {
            close();
            post(item.action);
        }
    }

    /** Takes every key while open. */
    boolean key(KeyEvent event) {
        int key = event.getKeyCode();
        boolean down = event.getAction() == KeyEvent.ACTION_DOWN;
        if (panels.isEmpty()) return true;
        Panel p = panels.get(Math.max(0, active));
        if (Ui.isOk(key)) {
            if (down) {
                if (event.getRepeatCount() == 0) okDown = true;
            } else if (okDown) {
                okDown = false;
                if (p.highlight >= 0) activate(p, p.highlight, true);
            }
            return true;
        }
        if (!down) return true;
        switch (key) {
            case KeyEvent.KEYCODE_DPAD_DOWN:
                closeBelow(active);
                p.step(1);
                break;
            case KeyEvent.KEYCODE_DPAD_UP:
                closeBelow(active);
                p.step(-1);
                break;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (p.highlight >= 0 && p.menu.items.get(p.highlight).sub != null) openSub(p, p.highlight, true);
                break;
            case KeyEvent.KEYCODE_DPAD_LEFT:
                if (active > 0) {
                    active--;
                    closeBelow(active);
                }
                break;
            case KeyEvent.KEYCODE_BACK:
            case KeyEvent.KEYCODE_ESCAPE:
                if (active > 0) {
                    active--;
                    closeBelow(active);
                } else {
                    close();
                }
                break;
            case KeyEvent.KEYCODE_MENU:
                close();
                break;
            default:
                break;
        }
        return true;
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) close();
        return true;
    }

    @Override public boolean onHoverEvent(MotionEvent event) { return true; }

    @Override public boolean onGenericMotionEvent(MotionEvent event) { return true; }

    private final class Panel extends View {
        final MenuList menu;
        private final TextPaint text = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final TextPaint keys = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Drawable[] icons;
        int highlight = -1;
        int parentRow = -1;
        int x0, y0, w, h;
        int scroll;

        /** Opens or closes submenus a moment after the highlight moves. */
        final Runnable follow = this::follow;

        private void follow() {
            if (highlight >= 0 && menu.items.get(highlight).sub != null) openSub(this, highlight, false);
            else if (panels.indexOf(this) >= 0) closeBelow(panels.indexOf(this));
        }

        Panel(MenuList menu) {
            super(MenuOverlay.this.getContext());
            this.menu = menu;
            float scale = getResources().getDisplayMetrics().scaledDensity;
            text.setTextSize(12 * scale);
            keys.setTextSize(11 * scale);
            keys.setColor(Ui.DIM);
            icons = new Drawable[menu.items.size()];
            for (int i = 0; i < icons.length; i++) {
                if (menu.items.get(i).icon != 0) {
                    icons[i] = getContext().getDrawable(menu.items.get(i).icon).mutate();
                }
            }
            GradientDrawable back = new GradientDrawable();
            back.setColor(0xFF252932);
            back.setCornerRadius(dp(6));
            back.setStroke(dp(1), 0xFF424958);
            setBackground(back);
            setElevation(dp(10));
        }

        private int dp(float v) { return Ui.dp(getContext(), v); }

        private int height(MenuList.Item item) { return dp(item.divider ? RULE : ROW); }

        int wantedWidth() {
            float widest = dp(150);
            for (MenuList.Item item : menu.items) {
                text.setTypeface(item.bold ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
                float width = dp(34) + text.measureText(item.label)
                        + (item.shortcut.isEmpty() ? dp(24) : keys.measureText(item.shortcut) + dp(36));
                widest = Math.max(widest, width);
            }
            return Math.round(Math.min(widest, dp(340)));
        }

        int wantedHeight() {
            int total = dp(8);
            for (MenuList.Item item : menu.items) total += height(item);
            return total;
        }

        int rowTop(int index) {
            int y = dp(4);
            for (int i = 0; i < index; i++) y += height(menu.items.get(i));
            return y;
        }

        private int rowAt(float y) {
            int top = dp(4) - scroll;
            for (int i = 0; i < menu.items.size(); i++) {
                int next = top + height(menu.items.get(i));
                if (y >= top && y < next) {
                    MenuList.Item item = menu.items.get(i);
                    return item.divider || !item.enabled ? -1 : i;
                }
                top = next;
            }
            return -1;
        }

        /** Moves the highlight to the next available item. */
        void step(int direction) {
            int n = menu.items.size();
            int i = highlight < 0 ? (direction > 0 ? -1 : n) : highlight;
            for (int tries = 0; tries < n; tries++) {
                i = Math.floorMod(i + direction, n);
                MenuList.Item item = menu.items.get(i);
                if (!item.divider && item.enabled) {
                    highlight = i;
                    reveal(i);
                    invalidate();
                    return;
                }
            }
        }

        private void reveal(int i) {
            int top = rowTop(i);
            if (top - scroll < 0) scroll = top;
            else if (h > 0 && top + dp(ROW) - scroll > h) scroll = top + dp(ROW) - h;
        }

        @Override protected void onDraw(Canvas canvas) {
            int y = dp(4) - scroll;
            for (int i = 0; i < menu.items.size(); i++) {
                MenuList.Item item = menu.items.get(i);
                int height = height(item);
                if (item.divider) {
                    fill.setColor(0xFF424958);
                    canvas.drawRect(dp(8), y + height / 2f, getWidth() - dp(8), y + height / 2f + dp(1), fill);
                } else {
                    if (i == highlight) {
                        fill.setColor(Ui.FOCUS);
                        canvas.drawRoundRect(dp(3), y, getWidth() - dp(3), y + height, dp(4), dp(4), fill);
                    }
                    int color = !item.enabled ? 0xFF656C79 : Ui.TEXT;
                    if (icons[i] != null) {
                        icons[i].setBounds(dp(9), y + (height - dp(16)) / 2, dp(25), y + (height + dp(16)) / 2);
                        icons[i].setAlpha(item.enabled ? 255 : 90);
                        icons[i].draw(canvas);
                    }
                    text.setColor(color);
                    text.setTypeface(item.bold ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
                    float baseline = y + height / 2f - (text.ascent() + text.descent()) / 2;
                    float right = getWidth() - dp(10);
                    if (item.sub != null) {
                        canvas.drawText("▸", right - text.measureText("▸"), baseline, text);
                        right -= dp(18);
                    } else if (!item.shortcut.isEmpty()) {
                        keys.setColor(i == highlight ? Ui.TEXT : Ui.DIM);
                        float width = keys.measureText(item.shortcut);
                        canvas.drawText(item.shortcut, right - width, baseline, keys);
                        right -= width + dp(14);
                    }
                    canvas.drawText(TextUtils.ellipsize(item.label, text, Math.max(0, right - dp(32)),
                            TextUtils.TruncateAt.END).toString(), dp(32), baseline, text);
                }
                y += height;
            }
        }

        private void point(float y) {
            int level = panels.indexOf(this);
            if (level < 0) return;
            active = level;
            // Moving into a submenu keeps it open and keeps its parent highlighted.
            if (level > 0) {
                Panel parent = panels.get(level - 1);
                parent.removeCallbacks(parent.follow);
                parent.highlight = parentRow;
                parent.invalidate();
            }
            int row = rowAt(y);
            if (row != highlight) {
                highlight = row;
                invalidate();
                removeCallbacks(follow);
                postDelayed(follow, 220);
            }
        }

        @Override public boolean onHoverEvent(MotionEvent event) {
            if (event.getActionMasked() != MotionEvent.ACTION_HOVER_EXIT) point(event.getY());
            return true;
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            if (event.getActionMasked() == MotionEvent.ACTION_UP) {
                int row = rowAt(event.getY());
                removeCallbacks(follow);
                if (row >= 0) activate(this, row, false);
            } else if (event.getActionMasked() != MotionEvent.ACTION_CANCEL) {
                point(event.getY());
            }
            return true;
        }

        @Override public boolean onGenericMotionEvent(MotionEvent event) {
            if (event.getActionMasked() == MotionEvent.ACTION_SCROLL) {
                int most = Math.max(0, wantedHeight() - getHeight());
                scroll = Math.max(0, Math.min(most,
                        scroll - Math.round(event.getAxisValue(MotionEvent.AXIS_VSCROLL) * dp(ROW))));
                invalidate();
            }
            return true;
        }
    }
}
