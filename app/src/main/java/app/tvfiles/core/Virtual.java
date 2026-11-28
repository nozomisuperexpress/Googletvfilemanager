package app.tvfiles.core;

/** Locations that are lists the app builds itself: the trash and search results. */
public final class Virtual {
    private static final String TRASH = "trash";
    private static final String FIND = "find:";
    private static final char SPLIT = '\u0001';

    private Virtual() {}

    public static Loc trash() { return new Loc(TRASH, "/"); }

    public static boolean isTrash(Loc loc) { return TRASH.equals(loc.fs); }

    public static Loc search(Loc base, String query) {
        return new Loc(FIND + base.fs, base.path + SPLIT + query.replace(SPLIT, ' '));
    }

    public static boolean isSearch(Loc loc) { return loc.fs.startsWith(FIND); }

    public static boolean isVirtual(Loc loc) { return isTrash(loc) || isSearch(loc); }

    /** The folder a search started in. */
    public static Loc base(Loc search) {
        return new Loc(search.fs.substring(FIND.length()), search.path.substring(0, search.path.indexOf(SPLIT)));
    }

    public static String query(Loc search) {
        return search.path.substring(search.path.indexOf(SPLIT) + 1);
    }

    /** True for a folder that has been moved to the trash, or anything inside one. */
    public static boolean insideTrash(Loc loc) {
        return (loc.path + "/").contains("/" + Trash.DIR + "/");
    }
}
