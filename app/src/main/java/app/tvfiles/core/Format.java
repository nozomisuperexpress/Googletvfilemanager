package app.tvfiles.core;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

public final class Format {
    private Format() {}

    public static String size(long bytes) {
        if (bytes < 1024) return bytes + " B";
        String[] units = {"KB", "MB", "GB", "TB"};
        double v = bytes / 1024.0;
        int u = 0;
        while (v >= 1024 && u < units.length - 1) {
            v /= 1024;
            u++;
        }
        return String.format(Locale.US, v < 10 ? "%.1f %s" : "%.0f %s", v, units[u]);
    }

    private static final ThreadLocal<SimpleDateFormat> DATE =
            ThreadLocal.withInitial(() -> new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US));

    public static String date(long time) {
        return time <= 0 ? "" : DATE.get().format(new Date(time));
    }

    public static String type(Entry e) {
        if (e.dir) return "Folder";
        String ext = PathUtil.extension(e.title());
        return ext.isEmpty() ? "File" : ext.toUpperCase(Locale.ROOT);
    }

    public static boolean isImage(String name) {
        switch (PathUtil.extension(name)) {
            case "jpg": case "jpeg": case "png": case "gif": case "webp":
            case "bmp": case "heic": case "heif": case "avif":
                return true;
            default:
                return false;
        }
    }

    public static boolean isArchive(String name) {
        String ext = PathUtil.extension(name);
        return ext.equals("zip") || ext.equals("7z") || name.toLowerCase(Locale.ROOT).endsWith(".7z.001");
    }
}
