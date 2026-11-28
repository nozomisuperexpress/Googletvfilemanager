package app.tvfiles.ui;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.View;
import app.tvfiles.core.Entry;
import app.tvfiles.core.Loc;
import java.util.ArrayList;
import java.util.List;

/**
 * What follows the pointer during a drag, in the manner of Windows Explorer: the see-through
 * icon or thumbnail of what is held (a pile with a count for several), and a small note saying
 * what letting go would do.
 */
final class DragView extends View {
    enum Effect { NONE, MOVE, COPY, BLOCKED }

    private final MainActivity host;
    private final IconPainter icons;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint words = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint where = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint number = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final RectF box = new RectF();
    private final List<Entry> items = new ArrayList<>();
    private final int[] origin = new int[2];
    private Loc folder;
    private int size;
    private float x, y;
    private Effect effect = Effect.NONE;
    private String verb = "";
    private String target = "";

    DragView(MainActivity host) {
        super(host);
        this.host = host;
        icons = new IconPainter(host);
        float sp = getResources().getDisplayMetrics().scaledDensity;
        words.setColor(Ui.TEXT);
        words.setTextSize(12 * sp);
        where.setColor(0xFF8DB8FF);
        where.setTextSize(12 * sp);
        number.setColor(0xFFFFFFFF);
        number.setTextSize(13 * sp);
        number.setTextAlign(Paint.Align.CENTER);
        number.setFakeBoldText(true);
    }

    private int dp(float v) { return Ui.dp(getContext(), v); }

    /** Takes hold of items of a folder; the first one is shown on top of the pile. */
    void start(List<Entry> held, Loc heldIn, int iconSize) {
        items.clear();
        items.addAll(held);
        folder = heldIn;
        size = iconSize;
        effect = Effect.NONE;
        setVisibility(VISIBLE);
    }

    /** Moves to a screen position and sets the note: its verb and the destination's name. */
    void update(float rawX, float rawY, Effect newEffect, String newVerb, String newTarget) {
        getLocationOnScreen(origin);
        x = rawX - origin[0];
        y = rawY - origin[1];
        // Before the first layout the position is not yet known.
        if (!isLaidOut()) {
            x = rawX;
            y = rawY;
        }
        effect = newEffect;
        verb = newVerb;
        target = newTarget;
        invalidate();
    }

    void stop() {
        items.clear();
        setVisibility(GONE);
    }

    /** The note as one line, such as "Move to Download". Empty when there is none. */
    String note() {
        if (effect == Effect.NONE || effect == Effect.BLOCKED) return "";
        return target.isEmpty() ? verb : verb + " " + target;
    }

    Effect effect() { return effect; }

    @Override protected void onDraw(Canvas canvas) {
        if (items.isEmpty()) return;
        int count = items.size();
        // The pointer holds the picture a little below its middle.
        int left = Math.round(x) - size / 2;
        int top = Math.round(y) - size * 2 / 3;
        int layers = Math.min(3, count);
        int step = dp(7);
        int reach = step * (layers - 1);
        int save = canvas.saveLayerAlpha(left - dp(4), top - reach - dp(4),
                left + size + reach + dp(4), top + size + dp(4), 185);
        for (int i = layers - 1; i >= 0; i--) {
            Entry e = items.get(i);
            icons.draw(canvas, e, e.at(folder), host.thumbs(), host::redraw,
                    left + step * i, top - step * i, size);
        }
        canvas.restoreToCount(save);
        if (count > 1) {
            String text = String.valueOf(count);
            float half = Math.max(dp(12), number.measureText(text) / 2 + dp(6));
            float cx = left + size / 2f, cy = top + size / 2f;
            box.set(cx - half, cy - dp(12), cx + half, cy + dp(12));
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(Ui.ACCENT);
            canvas.drawRoundRect(box, dp(12), dp(12), paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp(1.5f));
            paint.setColor(0xFFFFFFFF);
            canvas.drawRoundRect(box, dp(12), dp(12), paint);
            canvas.drawText(text, cx, cy - (number.ascent() + number.descent()) / 2, number);
        }
        drawNote(canvas);
    }

    private void drawNote(Canvas canvas) {
        if (effect == Effect.NONE) return;
        float glyph = dp(14);
        float pad = dp(6);
        String first = effect == Effect.BLOCKED ? "" : verb + (target.isEmpty() ? "" : " ");
        String second = effect == Effect.BLOCKED ? ""
                : TextUtils.ellipsize(target, where, dp(220), TextUtils.TruncateAt.MIDDLE).toString();
        float textWidth = words.measureText(first) + where.measureText(second);
        float width = pad * 2 + glyph + (textWidth > 0 ? pad + textWidth : 0);
        float height = dp(24);
        float left = x + dp(14);
        float top = y + dp(18);
        // Near an edge the note changes sides so that it stays readable.
        if (left + width > getWidth()) left = x - dp(10) - width;
        if (top + height > getHeight()) top = y - dp(10) - height;
        box.set(left, top, left + width, top + height);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0xF5222733);
        canvas.drawRoundRect(box, dp(3), dp(3), paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(dp(1));
        paint.setColor(0xFF5A6478);
        canvas.drawRoundRect(box, dp(3), dp(3), paint);

        float cx = left + pad + glyph / 2;
        float cy = top + height / 2;
        float r = glyph / 2 - dp(1);
        paint.setStrokeWidth(dp(2));
        if (effect == Effect.BLOCKED) {
            paint.setColor(0xFFFF6B6B);
            canvas.drawCircle(cx, cy, r, paint);
            float d = r * 0.7f;
            canvas.drawLine(cx - d, cy - d, cx + d, cy + d, paint);
        } else if (effect == Effect.COPY) {
            paint.setColor(0xFF63D68A);
            canvas.drawLine(cx - r, cy, cx + r, cy, paint);
            canvas.drawLine(cx, cy - r, cx, cy + r, paint);
        } else {
            paint.setColor(0xFF8DB8FF);
            canvas.drawLine(cx - r, cy, cx + r, cy, paint);
            canvas.drawLine(cx + r * 0.1f, cy - r * 0.8f, cx + r, cy, paint);
            canvas.drawLine(cx + r * 0.1f, cy + r * 0.8f, cx + r, cy, paint);
        }
        paint.setStyle(Paint.Style.FILL);
        if (textWidth > 0) {
            float baseline = cy - (words.ascent() + words.descent()) / 2;
            float at = left + pad * 2 + glyph;
            canvas.drawText(first, at, baseline, words);
            canvas.drawText(second, at + words.measureText(first), baseline, where);
        }
    }
}
