package app.tvfiles.core;

/** One file or folder as listed by a {@link Fs}. */
public final class Entry {
    public final String name;
    public final boolean dir;
    public final long size;
    public final long modified;
    public final boolean link;

    public Entry(String name, boolean dir, long size, long modified) {
        this(name, dir, size, modified, false);
    }

    public Entry(String name, boolean dir, long size, long modified, boolean link) {
        this.name = name;
        this.dir = dir;
        this.size = size;
        this.modified = modified;
        this.link = link;
    }
}
