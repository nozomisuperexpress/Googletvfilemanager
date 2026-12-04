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

    /** "1 item" or "1,234 items". */
    public static String items(long count) {
        return String.format(Locale.US, "%,d %s", count, count == 1 ? "item" : "items");
    }

    /** What a measured folder holds, such as "1,234 items · 2.3 GB"; a "+" if some couldn't be read. */
    public static String folder(Usage.Folder f) {
        return items(f.items()) + " · " + size(f.bytes) + (f.unreadable > 0 ? "+" : "");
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

    /** What sort of thing an item is, in words, such as "PNG image (.png)". */
    public static String kind(Entry e) {
        if (e.dir) return e.link ? "Link to a folder" : "File folder";
        String ext = PathUtil.extension(e.title());
        if (ext.isEmpty()) return "File";
        String upper = ext.toUpperCase(Locale.ROOT);
        String what;
        if (isImage(e.title())) {
            what = upper + " image";
        } else if (isArchive(e.title())) {
            what = (ext.equals("zip") ? "ZIP" : "7-Zip") + " archive";
        } else {
            switch (ext) {
                case "mp4": case "mkv": case "avi": case "mov": case "webm": case "ts": case "m4v":
                    what = upper + " video";
                    break;
                case "mp3": case "flac": case "m4a": case "ogg": case "wav": case "aac":
                    what = upper + " audio";
                    break;
                case "apk": what = "Android app package"; break;
                case "txt": what = "Text document"; break;
                case "pdf": what = "PDF document"; break;
                case "nes": what = "NES game"; break;
                case "sfc": case "smc": what = "Super Nintendo game"; break;
                case "gb": what = "Game Boy game"; break;
                case "gbc": what = "Game Boy Color game"; break;
                case "gba": what = "Game Boy Advance game"; break;
                case "n64": case "z64": case "v64": what = "Nintendo 64 game"; break;
                case "nds": what = "Nintendo DS game"; break;
                case "sms": what = "Master System game"; break;
                case "gg": what = "Game Gear game"; break;
                case "gen": what = "Genesis / Mega Drive game"; break;
                case "a26": what = "Atari 2600 game"; break;
                case "pce": what = "PC Engine game"; break;
                case "iso": case "chd": case "cue": what = upper + " disc image"; break;
                default: what = upper + " file"; break;
            }
        }
        return what + " (." + ext + ")";
    }

    private static final ThreadLocal<SimpleDateFormat> LONG_DATE = ThreadLocal.withInitial(
            () -> new SimpleDateFormat("EEEE, MMMM d, yyyy, h:mm:ss a", Locale.US));

    public static String longDate(long time) {
        return time <= 0 ? "" : LONG_DATE.get().format(new Date(time));
    }

    /** A size both ways, as a desktop shows it: "1.4 MB (1,468,006 bytes)". */
    public static String exactSize(long bytes) {
        if (bytes < 1024) return bytes + (bytes == 1 ? " byte" : " bytes");
        return size(bytes) + String.format(Locale.US, " (%,d bytes)", bytes);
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
