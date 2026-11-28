package app.tvfiles.web;

import app.tvfiles.core.Conflicts;
import app.tvfiles.core.Entry;
import app.tvfiles.core.FileSink;
import app.tvfiles.core.LocalFs;
import app.tvfiles.core.PathUtil;
import app.tvfiles.core.Progress;
import app.tvfiles.core.Transfer;
import app.tvfiles.core.Trash;
import app.tvfiles.core.Tree;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * What a browser may do with the TV's files. Everything is confined to the storage volumes
 * given; any path leading elsewhere, or into the trash, is refused.
 */
final class SharedFiles {
    /** A storage volume offered to the browser. */
    static final class Root {
        final String name;
        final String path;

        Root(String name, String path) {
            this.name = name;
            this.path = path;
        }
    }

    /** A request that can't be carried out, with the words to show for it. */
    static final class Refused extends IOException {
        final int status;

        Refused(int status, String message) {
            super(message);
            this.status = status;
        }
    }

    private final LocalFs fs = new LocalFs();
    private final WebServer.Host host;

    SharedFiles(WebServer.Host host) { this.host = host; }

    List<Root> roots() {
        List<Root> out = new ArrayList<>();
        for (String[] r : host.roots()) out.add(new Root(r[0], r[1]));
        return out;
    }

    private static boolean within(String path, String folder) {
        return path.equals(folder) || path.startsWith(folder.endsWith("/") ? folder : folder + "/");
    }

    /** The volume holding a path whose links have been followed, or null. */
    private Root rootOf(File canonical) throws IOException {
        for (Root r : roots()) {
            if (within(canonical.getPath(), new File(r.path).getCanonicalPath())) return r;
        }
        return null;
    }

    private static boolean inTrash(File file) {
        for (File f = file; f != null; f = f.getParentFile()) {
            if (f.getName().equals(Trash.DIR)) return true;
        }
        return false;
    }

    private static Refused outside() {
        return new Refused(403, "That location isn't shared");
    }

    /** A folder to look in or put things in. */
    File folder(String path) throws IOException {
        if (path == null || !path.startsWith("/") || path.indexOf('\0') >= 0) throw outside();
        File f = new File(path).getCanonicalFile();
        if (rootOf(f) == null || inTrash(f)) throw outside();
        if (!f.isDirectory()) throw new Refused(404, "That folder no longer exists");
        return f;
    }

    /**
     * An existing file or folder, named by its own entry: a link is not followed, though it must
     * lead somewhere shared.
     */
    File item(String path) throws IOException {
        if (path == null || !path.startsWith("/") || path.indexOf('\0') >= 0) throw outside();
        File given = new File(path);
        String name = given.getName();
        if (given.getParent() == null || !PathUtil.validName(name)) throw outside();
        File parent = given.getParentFile().getCanonicalFile();
        File item = new File(parent, name);
        if (rootOf(parent) == null || inTrash(item) || rootOf(item.getCanonicalFile()) == null) throw outside();
        if (fs.stat(item.getPath()) == null) throw new Refused(404, name + " no longer exists");
        return item;
    }

    /** Like item, but never a whole volume, which can't be renamed, moved or removed. */
    private File changeable(String path) throws IOException {
        File item = item(path);
        for (Root r : roots()) {
            // Nor may a folder holding a volume.
            if (within(new File(r.path).getCanonicalPath(), item.getCanonicalPath())) {
                throw new Refused(403, "A whole drive can't be changed this way");
            }
        }
        return item;
    }

    private static boolean hiddenName(String name, boolean showHidden) {
        return name.equals(Trash.DIR) || FileSink.isTempName(name) || (!showHidden && name.startsWith("."));
    }

    List<Entry> list(File folder, boolean showHidden) throws IOException {
        List<Entry> out = new ArrayList<>();
        for (Entry e : fs.list(folder.getPath())) if (!hiddenName(e.name, showHidden)) out.add(e);
        return out;
    }

    /** The folder above, or null at the top of a volume. */
    String parent(File folder) throws IOException {
        for (Root r : roots()) {
            if (folder.getPath().equals(new File(r.path).getCanonicalPath())) return null;
        }
        return folder.getParent();
    }

    long free(File folder) { return fs.freeSpace(folder.getPath()); }

    private static String validName(String name) throws Refused {
        String trimmed = name == null ? "" : name.trim();
        if (!PathUtil.validName(trimmed) || trimmed.equals(Trash.DIR)) {
            throw new Refused(400, "That name can't be used");
        }
        return trimmed;
    }

    void makeFolder(String parent, String name) throws IOException {
        File f = new File(folder(parent), validName(name));
        if (f.exists()) throw new Refused(409, "\"" + f.getName() + "\" already exists");
        fs.mkdir(f.getPath());
    }

    void rename(String path, String name) throws IOException {
        File item = changeable(path);
        File target = new File(item.getParentFile(), validName(name));
        if (target.equals(item)) return;
        fs.rename(item.getPath(), target.getPath());
    }

    /** The parts of a relative upload path, such as a file inside a dropped folder. */
    private static List<String> segments(String relative) throws Refused {
        List<String> parts = PathUtil.safeSegments(relative);
        if (parts == null || parts.contains(Trash.DIR)) throw new Refused(400, "That name can't be used");
        return parts;
    }

    /** Makes the folders of a relative path below base, which must stay shared. */
    private File descend(File base, List<String> parts) throws IOException {
        File at = base;
        for (String part : parts) {
            File next = new File(at, part);
            if (next.exists() && !next.isDirectory()) {
                throw new Refused(409, "\"" + part + "\" is a file, so a folder can't take its place");
            }
            fs.mkdir(next.getPath());
            at = folder(next.getPath());
        }
        return at;
    }

    /** Creates a folder and any folders leading to it, merging with those already there. */
    void makeFolders(String base, String relative) throws IOException {
        descend(folder(base), segments(relative));
    }

    /** Which of these relative paths are already taken. */
    List<String> existing(String base, List<?> relative) throws IOException {
        File folder = folder(base);
        List<String> out = new ArrayList<>();
        for (Object o : relative) {
            if (!(o instanceof String)) continue;
            List<String> parts = segments((String) o);
            if (new File(folder, String.join("/", parts)).exists()) out.add((String) o);
        }
        return out;
    }

    /**
     * Receives one file. It is written under a temporary name and takes its own only once all of
     * it has arrived. Returns the name used, or null when it was skipped.
     */
    String receive(String base, String relative, InputStream in, long length, long modified,
            Conflicts.Choice choice) throws IOException {
        List<String> parts = segments(relative);
        File dir = descend(folder(base), parts.subList(0, parts.size() - 1));
        String name = parts.get(parts.size() - 1);
        File target = new File(dir, name);
        boolean replace = false;
        if (target.exists()) {
            if (choice == Conflicts.Choice.SKIP) return null;
            if (choice == Conflicts.Choice.REPLACE) {
                if (target.isDirectory()) throw new Refused(409, "\"" + name + "\" is a folder there");
                replace = true;
            } else {
                name = PathUtil.uniqueName(name, false, n -> new File(dir, n).exists());
            }
        }
        long free = fs.freeSpace(dir.getPath());
        if (free >= 0 && length > free) throw new Refused(507, "Not enough free space on the TV");
        FileSink sink = new FileSink(fs, dir.getPath());
        try {
            byte[] buffer = new byte[256 * 1024];
            int n;
            while ((n = in.read(buffer)) != -1) sink.write(buffer, 0, n);
            if (sink.written() != length) throw new IOException("The file didn't arrive completely");
            sink.commit(name, replace, modified);
        } finally {
            sink.abort();
        }
        return name;
    }

    /** Items chosen for an action, all checked before any is touched. */
    List<File> chosen(List<?> paths, boolean toChange) throws IOException {
        if (paths == null || paths.isEmpty()) throw new Refused(400, "Nothing is selected");
        List<File> out = new ArrayList<>();
        for (Object o : paths) {
            String path = o instanceof String ? (String) o : null;
            out.add(toChange ? changeable(path) : item(path));
        }
        return out;
    }

    /** Deletes, or moves to the trash of the volume. Returns a summary. */
    String delete(List<File> items, boolean permanently, Progress progress) throws IOException {
        int done = 0;
        List<String> errors = new ArrayList<>();
        for (File item : items) {
            progress.check();
            progress.setCurrent(item.getName());
            try {
                if (permanently) {
                    Tree.delete(fs, item.getPath(), progress);
                } else {
                    Root root = rootOf(item.getParentFile());
                    if (root == null) throw outside();
                    Trash.move(item.getPath(), new File(root.path).getCanonicalPath());
                }
                done++;
            } catch (Progress.Cancelled e) {
                throw e;
            } catch (IOException e) {
                errors.add(item.getName() + ": " + e.getMessage());
            }
        }
        if (!errors.isEmpty()) throw new IOException(String.join("\n", errors));
        return (permanently ? "Deleted " : "Moved to the trash: ") + done + " item(s)";
    }

    /** Copies or moves within the TV. Returns a summary. */
    String transfer(List<File> items, File to, boolean move, Conflicts.Choice choice, Progress progress)
            throws IOException {
        List<String> paths = new ArrayList<>();
        for (File item : items) paths.add(item.getPath());
        Transfer.Result r = new Transfer(fs, fs, move,
                (name, existing, incoming, canReplace) -> new Conflicts.Decision(choice, true), progress)
                .run(paths, to.getPath());
        if (r.cancelled) throw new Progress.Cancelled();
        if (!r.errors.isEmpty()) throw new IOException(String.join("\n", r.errors));
        return (move ? "Moved " : "Copied ") + r.files + " item(s)"
                + (r.skipped > 0 ? ", skipped " + r.skipped : "");
    }

    /** Writes the items and everything inside them as a ZIP file. */
    void zip(List<File> items, OutputStream out) throws IOException {
        ZipOutputStream zip = new ZipOutputStream(out);
        // Speed matters more than size: TV processors are slow and the network is local.
        zip.setLevel(Deflater.NO_COMPRESSION);
        List<String> used = new ArrayList<>();
        byte[] buffer = new byte[256 * 1024];
        for (File item : items) {
            String name = PathUtil.uniqueName(item.getName(), item.isDirectory(), used::contains);
            used.add(name);
            add(zip, item, name, buffer);
        }
        zip.finish();
    }

    private void add(ZipOutputStream zip, File file, String name, byte[] buffer) throws IOException {
        Entry e = fs.stat(file.getPath());
        // Links are left out, as they may lead anywhere.
        if (e == null || e.link) return;
        if (e.dir) {
            List<Entry> children = fs.list(file.getPath());
            ZipEntry folder = new ZipEntry(name + "/");
            folder.setTime(e.modified);
            zip.putNextEntry(folder);
            zip.closeEntry();
            for (Entry child : children) {
                if (hiddenName(child.name, true)) continue;
                add(zip, new File(file, child.name), name + "/" + child.name, buffer);
            }
            return;
        }
        ZipEntry entry = new ZipEntry(name);
        entry.setTime(e.modified);
        zip.putNextEntry(entry);
        try (InputStream in = fs.openRead(file.getPath())) {
            int n;
            while ((n = in.read(buffer)) != -1) zip.write(buffer, 0, n);
        }
        zip.closeEntry();
    }
}
