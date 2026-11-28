package app.tvfiles.core;

import java.util.Objects;

/** A folder or file on a particular storage. */
public final class Loc {
    public final String fs;
    public final String path;

    public Loc(String fs, String path) {
        this.fs = fs;
        this.path = path;
    }

    public Loc child(String name) { return new Loc(fs, PathUtil.join(path, name)); }
    public Loc parent() { return new Loc(fs, PathUtil.parent(path)); }

    /** Inverse of toString; returns the fallback for anything malformed. */
    public static Loc parse(String text, Loc fallback) {
        if (text == null) return fallback;
        int bar = text.indexOf('|');
        if (bar < 1 || !text.startsWith("/", bar + 1)) return fallback;
        return new Loc(text.substring(0, bar), text.substring(bar + 1));
    }

    @Override public String toString() { return fs + "|" + path; }

    @Override public boolean equals(Object o) {
        return o instanceof Loc && fs.equals(((Loc) o).fs) && path.equals(((Loc) o).path);
    }

    @Override public int hashCode() { return Objects.hash(fs, path); }
}
