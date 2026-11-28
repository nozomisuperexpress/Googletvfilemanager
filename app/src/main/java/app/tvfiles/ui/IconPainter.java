package app.tvfiles.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.text.TextPaint;
import app.tvfiles.App;
import app.tvfiles.core.Entry;
import app.tvfiles.core.Format;
import app.tvfiles.core.Fs;
import app.tvfiles.core.Loc;
import app.tvfiles.core.PathUtil;
import java.util.Locale;

/**
 * Draws the picture for a file or folder: a thumbnail for an image, otherwise a drawn icon.
 * The file views, the drag image and the properties box all look alike because they use this.
 */
final class IconPainter {
    private final Context context;
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bitmapPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final TextPaint badge = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final Rect source = new Rect();
    private final Path shape = new Path();

    IconPainter(Context context) {
        this.context = context;
        badge.setColor(0xFFFFFFFF);
        badge.setTextAlign(Paint.Align.CENTER);
        badge.setFakeBoldText(true);
    }

    /** Fills a square at x, y. Redraw runs if a thumbnail arrives later. */
    void draw(Canvas canvas, Entry e, Loc at, Thumbs thumbs, Runnable redraw, int x, int y, int size) {
        if (!e.dir && Format.isImage(e.title())) {
            Fs fs = App.get().places().fs(at.fs);
            Bitmap b = fs == null ? null : thumbs.get(fs, at.path, e, size, redraw);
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
        if (size >= Ui.dp(context, 40) && !ext.isEmpty() && ext.length() <= 4) {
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
}
