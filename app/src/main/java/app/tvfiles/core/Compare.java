package app.tvfiles.core;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Compares the contents of two folders by name, size and date. Names are matched without regard
 * to capitals, as Windows shares and TV storage treat them. Nothing is ever changed.
 */
public final class Compare {
    public enum State {
        /** The same on both sides. */
        SAME,
        /** Not on the other side. */
        ONLY_HERE,
        /** On both sides, and this one was changed later. */
        NEWER,
        /** On both sides, and the other one was changed later. */
        OLDER,
        /** Sizes differ with matching dates, or a file faces a folder. */
        DIFFERENT,
        /** A folder with something different inside. */
        FOLDER_DIFFERS,
        /** A folder still being looked through. */
        CHECKING,
        /** A folder too large or impossible to look through. */
        UNKNOWN;

        /** Whether copying this item to the other side would bring it something new. */
        public boolean worthCopying() {
            return this == ONLY_HERE || this == NEWER || this == DIFFERENT;
        }
    }

    /** Dates closer than this count as equal; some storage only keeps even seconds. */
    static final long SLACK = 2000;

    private Compare() {}

    private static String key(String name) { return name.toLowerCase(Locale.ROOT); }

    /** Each item's counterpart on the other side, keyed by the item's name. */
    public static Map<String, Entry> match(List<Entry> here, List<Entry> there) {
        Map<String, Entry> exact = new HashMap<>();
        Map<String, Entry> loose = new HashMap<>();
        for (Entry e : there) {
            exact.put(e.name, e);
            loose.put(key(e.name), e);
        }
        Map<String, Entry> out = new LinkedHashMap<>();
        for (Entry e : here) {
            Entry other = exact.get(e.name);
            if (other == null) other = loose.get(key(e.name));
            if (other != null) out.put(e.name, other);
        }
        return out;
    }

    /** How an item stands against its counterpart, which may be null. */
    public static State state(Entry here, Entry there) {
        if (there == null) return State.ONLY_HERE;
        if (here.dir != there.dir) return State.DIFFERENT;
        if (here.dir) return State.CHECKING;
        if (here.modified > 0 && there.modified > 0) {
            if (here.modified - there.modified > SLACK) return State.NEWER;
            if (there.modified - here.modified > SLACK) return State.OLDER;
        }
        return here.size == there.size ? State.SAME : State.DIFFERENT;
    }

    /**
     * Looks through two folders for any difference: FOLDER_DIFFERS, SAME, or UNKNOWN when they
     * hold more than the limit or can't be read.
     */
    public static State folders(Fs a, String pathA, Fs b, String pathB, boolean hidden, int limit,
            Progress progress) throws Progress.Cancelled {
        try {
            return walk(a, pathA, b, pathB, hidden, new int[] {limit}, progress);
        } catch (Progress.Cancelled e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            return State.UNKNOWN;
        }
    }

    private static State walk(Fs a, String pathA, Fs b, String pathB, boolean hidden, int[] left,
            Progress progress) throws IOException {
        progress.check();
        List<Entry> here = visible(a.list(pathA), hidden);
        List<Entry> there = visible(b.list(pathB), hidden);
        if (here.size() != there.size()) return State.FOLDER_DIFFERS;
        left[0] -= here.size();
        if (left[0] < 0) return State.UNKNOWN;
        Map<String, Entry> pairs = match(here, there);
        if (pairs.size() != here.size()) return State.FOLDER_DIFFERS;
        // The files here are compared before going deeper, which finds most differences sooner.
        for (Entry e : here) {
            State s = state(e, pairs.get(e.name));
            if (s != State.SAME && s != State.CHECKING) return State.FOLDER_DIFFERS;
        }
        State result = State.SAME;
        for (Entry e : here) {
            Entry other = pairs.get(e.name);
            if (!e.dir || e.link || other.link) continue;
            State s = walk(a, PathUtil.join(pathA, e.name), b, PathUtil.join(pathB, other.name), hidden,
                    left, progress);
            if (s == State.FOLDER_DIFFERS) return s;
            if (s == State.UNKNOWN) result = s;
        }
        return result;
    }

    private static List<Entry> visible(List<Entry> all, boolean hidden) {
        List<Entry> out = new ArrayList<>(all.size());
        for (Entry e : all) {
            if (e.name.equals(Trash.DIR) || FileSink.isTempName(e.name)) continue;
            if (hidden || !e.name.startsWith(".")) out.add(e);
        }
        return out;
    }
}
