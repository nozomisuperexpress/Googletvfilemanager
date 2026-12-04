package app.tvfiles.core;

import java.util.Comparator;
import java.util.function.ToLongFunction;

public final class Sorter {
    public enum Key { NAME, SIZE, DATE, TYPE }

    private Sorter() {}

    /** Folders always come first; the direction applies within each group. */
    public static Comparator<Entry> comparator(Key key, boolean ascending) {
        return comparator(key, ascending, e -> e.size);
    }

    /** As above, with sizes from elsewhere, such as measured folder sizes. */
    public static Comparator<Entry> comparator(Key key, boolean ascending, ToLongFunction<Entry> size) {
        Comparator<Entry> byName = (a, b) -> natural(a.title(), b.title());
        Comparator<Entry> c;
        switch (key) {
            case SIZE: c = Comparator.<Entry>comparingLong(size).thenComparing(byName); break;
            case DATE: c = Comparator.<Entry>comparingLong(e -> e.modified).thenComparing(byName); break;
            case TYPE: c = Comparator.<Entry, String>comparing(e -> e.dir ? "" : PathUtil.extension(e.title()))
                    .thenComparing(byName); break;
            default: c = byName;
        }
        if (!ascending) c = c.reversed();
        Comparator<Entry> folders = Comparator.comparing(e -> !e.dir);
        return folders.thenComparing(c);
    }

    /** Case-insensitive comparison where "file2" sorts before "file10". */
    public static int natural(String a, String b) {
        int i = 0, j = 0;
        while (i < a.length() && j < b.length()) {
            char x = a.charAt(i), y = b.charAt(j);
            if (digit(x) && digit(y)) {
                int si = i, sj = j;
                while (i < a.length() && digit(a.charAt(i))) i++;
                while (j < b.length() && digit(b.charAt(j))) j++;
                while (si < i - 1 && a.charAt(si) == '0') si++;
                while (sj < j - 1 && b.charAt(sj) == '0') sj++;
                int byLength = (i - si) - (j - sj);
                if (byLength != 0) return byLength;
                int byDigits = a.substring(si, i).compareTo(b.substring(sj, j));
                if (byDigits != 0) return byDigits;
            } else {
                int d = Character.toLowerCase(x) - Character.toLowerCase(y);
                if (d != 0) return d;
                i++;
                j++;
            }
        }
        int rest = (a.length() - i) - (b.length() - j);
        return rest != 0 ? rest : a.compareTo(b);
    }

    private static boolean digit(char c) { return c >= '0' && c <= '9'; }
}
