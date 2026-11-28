package app.tvfiles.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Predicate;

public final class PathUtil {
    private PathUtil() {}

    public static String join(String dir, String name) {
        return dir.endsWith("/") ? dir + name : dir + "/" + name;
    }

    public static String parent(String path) {
        int i = path.lastIndexOf('/');
        return i <= 0 ? "/" : path.substring(0, i);
    }

    public static String name(String path) {
        return path.substring(path.lastIndexOf('/') + 1);
    }

    /** Lower-case extension without the dot, or "". */
    public static String extension(String name) {
        int i = name.lastIndexOf('.');
        return i <= 0 ? "" : name.substring(i + 1).toLowerCase(Locale.ROOT);
    }

    public static String baseName(String name) {
        int i = name.lastIndexOf('.');
        return i <= 0 ? name : name.substring(0, i);
    }

    /** True if name can be used as a single file name. */
    public static boolean validName(String name) {
        return !name.isEmpty() && !name.equals(".") && !name.equals("..")
                && name.indexOf('/') < 0 && name.indexOf('\\') < 0 && name.indexOf('\0') < 0;
    }

    /**
     * Splits an untrusted relative path (from an archive or the network) into safe segments.
     * Returns null if the path tries to leave the destination folder or is empty.
     */
    public static List<String> safeSegments(String untrusted) {
        if (untrusted == null) return null;
        List<String> out = new ArrayList<>();
        for (String part : untrusted.replace('\\', '/').split("/")) {
            if (part.isEmpty() || part.equals(".")) continue;
            if (part.equals("..") || part.indexOf('\0') >= 0) return null;
            out.add(part);
        }
        return out.isEmpty() ? null : out;
    }

    /** "photo.jpg" becomes "photo (1).jpg", then "photo (2).jpg", until unused. */
    public static String uniqueName(String name, boolean dir, Predicate<String> taken) {
        if (!taken.test(name)) return name;
        String base = dir ? name : baseName(name);
        String ext = name.substring(base.length());
        for (int i = 1; ; i++) {
            String candidate = base + " (" + i + ")" + ext;
            if (!taken.test(candidate)) return candidate;
        }
    }
}
