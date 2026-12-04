package app.tvfiles.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.MotionEvent;
import android.view.View;
import app.tvfiles.core.Format;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntConsumer;

/** A circle divided in proportion to sizes, with a total written in the middle. */
final class RingView extends View {
    static final class Slice {
        final long bytes;
        final int color;
        /** The row of the list beside the ring that this belongs to, or -1. */
        final int row;
        final String label;

        Slice(long bytes, int color, int row, String label) {
            this.bytes = bytes;
            this.color = color;
            this.row = row;
            this.label = label;
        }
    }

    private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint big = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint small = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final RectF box = new RectF();
    private List<Slice> slices = new ArrayList<>();
    private String title = "", caption = "";
    private int lit = -1;
    private IntConsumer clicked;

    RingView(Context c) {
        super(c);
        ring.setStyle(Paint.Style.STROKE);
        float sp = getResources().getDisplayMetrics().scaledDensity;
        big.setColor(Ui.TEXT);
        big.setTextSize(24 * sp);
        big.setTextAlign(Paint.Align.CENTER);
        small.setColor(Ui.DIM);
        small.setTextSize(12 * sp);
        small.setTextAlign(Paint.Align.CENTER);
    }

    void set(List<Slice> parts, String total, String under) {
        slices = parts;
        title = total;
        caption = under;
        invalidate();
    }

    /** Draws the slice of one row of the list wider than the others. */
    void light(int row) {
        lit = row;
        invalidate();
    }

    void onSlice(IntConsumer action) { clicked = action; }

    private float radius() {
        return Math.max(1, Math.min(getWidth(), getHeight()) / 2f - Ui.dp(getContext(), 10));
    }

    private long total() {
        long sum = 0;
        for (Slice s : slices) sum += s.bytes;
        return sum;
    }

    private Slice litSlice() {
        for (Slice s : slices) if (lit >= 0 && s.row == lit) return s;
        return null;
    }

    @Override protected void onDraw(Canvas canvas) {
        float cx = getWidth() / 2f, cy = getHeight() / 2f;
        float outer = radius();
        float thick = outer * 0.28f;
        float r = outer - thick / 2;
        box.set(cx - r, cy - r, cx + r, cy + r);
        long sum = total();
        if (sum <= 0) {
            ring.setStrokeWidth(thick);
            ring.setColor(Ui.BAR);
            canvas.drawOval(box, ring);
        } else {
            float from = -90;
            for (Slice s : slices) {
                float sweep = 360f * s.bytes / sum;
                boolean wide = lit >= 0 && s.row == lit;
                ring.setStrokeWidth(wide ? thick + Ui.dp(getContext(), 9) : thick);
                ring.setColor(s.color);
                // A hair of space keeps neighbouring slices apart.
                canvas.drawArc(box, from, Math.max(0.3f, sweep - (sweep > 2 ? 0.8f : 0)), false, ring);
                from += sweep;
            }
        }
        float room = (outer - thick) * 1.7f;
        Slice s = litSlice();
        String top = s == null ? title : Format.size(s.bytes);
        String bottom = s == null ? caption : s.label;
        canvas.drawText(TextUtils.ellipsize(top, big, room, TextUtils.TruncateAt.END).toString(),
                cx, cy, big);
        canvas.drawText(TextUtils.ellipsize(bottom, small, room, TextUtils.TruncateAt.MIDDLE).toString(),
                cx, cy - small.ascent() + Ui.dp(getContext(), 6), small);
    }

    /** The slice under a point, or null. */
    private Slice at(float x, float y) {
        float dx = x - getWidth() / 2f, dy = y - getHeight() / 2f;
        double distance = Math.hypot(dx, dy);
        float outer = radius();
        if (distance > outer + Ui.dp(getContext(), 8) || distance < outer * 0.65f) return null;
        double turn = (Math.toDegrees(Math.atan2(dy, dx)) + 450) % 360;
        long sum = total();
        double from = 0;
        for (Slice s : slices) {
            from += sum <= 0 ? 0 : 360.0 * s.bytes / sum;
            if (turn < from) return s;
        }
        return null;
    }

    @Override public boolean onHoverEvent(MotionEvent event) {
        Slice s = event.getActionMasked() == MotionEvent.ACTION_HOVER_EXIT ? null : at(event.getX(), event.getY());
        light(s == null ? -1 : s.row);
        return true;
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_UP) {
            Slice s = at(event.getX(), event.getY());
            if (s != null && s.row >= 0 && clicked != null) clicked.accept(s.row);
        }
        return true;
    }
}
