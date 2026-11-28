package app.tvfiles.core;

/** One item in a folder, in the trash, or in a list of search results. */
public final class Entry {
    /** Unique within its list. In an ordinary folder this is the file name. */
    public final String name;
    public final boolean dir;
    public final long size;
    public final long modified;
    public final boolean link;
    /** Where the item really is, for lists that gather items from several folders; else null. */
    public final Loc origin;
    private final String label;
    /** The folder shown beside a gathered item. */
    public final String note;

    public Entry(String name, boolean dir, long size, long modified) {
        this(name, dir, size, modified, false);
    }

    public Entry(String name, boolean dir, long size, long modified, boolean link) {
        this(name, dir, size, modified, link, null, null, null);
    }

    private Entry(String name, boolean dir, long size, long modified, boolean link,
            Loc origin, String label, String note) {
        this.name = name;
        this.dir = dir;
        this.size = size;
        this.modified = modified;
        this.link = link;
        this.origin = origin;
        this.label = label;
        this.note = note;
    }

    /** An entry of a gathered list: keyed by its location and shown under its own name. */
    public static Entry gathered(Loc origin, String label, String note, boolean dir, long size,
            long modified, boolean link) {
        return new Entry(origin.toString(), dir, size, modified, link, origin, label, note);
    }

    /** The name to show and to give a copy. */
    public String title() { return label != null ? label : name; }

    /** The item's real location when listed in the given folder. */
    public Loc at(Loc folder) { return origin != null ? origin : folder.child(name); }
}
