package app.tvfiles;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import app.tvfiles.core.Conflicts;
import app.tvfiles.core.Entry;
import app.tvfiles.core.Json;
import app.tvfiles.core.Layout;
import app.tvfiles.core.LocalFs;
import app.tvfiles.core.PathUtil;
import app.tvfiles.core.Progress;
import app.tvfiles.core.Selection;
import app.tvfiles.core.Sorter;
import app.tvfiles.core.Transfer;
import app.tvfiles.core.Trash;
import app.tvfiles.core.Tree;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class CoreTest {
    @Rule public TemporaryFolder tmp = new TemporaryFolder();

    private final LocalFs fs = new LocalFs();

    /** The same files seen through a second connection, so renames and ids differ. */
    private static class OtherFs implements app.tvfiles.core.Fs {
        private final LocalFs in = new LocalFs();
        @Override public String id() { return "other"; }
        @Override public List<Entry> list(String p) throws IOException { return in.list(p); }
        @Override public Entry stat(String p) throws IOException { return in.stat(p); }
        @Override public java.io.InputStream openRead(String p) throws IOException { return in.openRead(p); }
        @Override public java.io.OutputStream openWrite(String p) throws IOException { return in.openWrite(p); }
        @Override public RandomSource openRandom(String p) throws IOException { return in.openRandom(p); }
        @Override public void mkdir(String p) throws IOException { in.mkdir(p); }
        @Override public void delete(String p) throws IOException { in.delete(p); }
        @Override public void rename(String a, String b) throws IOException { in.rename(a, b); }
        @Override public void setModified(String p, long t) { in.setModified(p, t); }
        @Override public String identity(String p) { return "other:" + p; }
        @Override public long freeSpace(String p) { return -1; }
    }

    private File write(File dir, String name, String text) throws IOException {
        File f = new File(dir, name);
        f.getParentFile().mkdirs();
        Files.write(f.toPath(), text.getBytes(StandardCharsets.UTF_8));
        return f;
    }

    private static String read(File f) throws IOException {
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }

    private static Conflicts always(Conflicts.Choice choice) {
        return (n, a, b, can) -> new Conflicts.Decision(choice, false);
    }

    private static Transfer.Result run(app.tvfiles.core.Fs from, app.tvfiles.core.Fs to, boolean move,
            Conflicts.Choice choice, File source, File dest) {
        return new Transfer(from, to, move, always(choice), new Progress())
                .run(Collections.singletonList(source.getPath()), dest.getPath());
    }

    private static void noPartFiles(File dir) {
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File f : files) {
            assertFalse(f.getName(), f.getName().endsWith(".part"));
            if (f.isDirectory()) noPartFiles(f);
        }
    }

    @Test public void copiesTree() throws IOException {
        File src = tmp.newFolder("src"), dst = tmp.newFolder("dst");
        write(src, "a/b/c.txt", "hello");
        write(src, "a/d.txt", "world");
        Transfer.Result r = run(fs, fs, false, Conflicts.Choice.SKIP, new File(src, "a"), dst);
        assertTrue(r.errors.toString(), r.errors.isEmpty());
        assertEquals(2, r.files);
        assertEquals("hello", read(new File(dst, "a/b/c.txt")));
        assertTrue(new File(src, "a/d.txt").exists());
        noPartFiles(dst);
    }

    @Test public void moveByRenameAndByCopy() throws IOException {
        for (boolean cross : new boolean[] {false, true}) {
            File src = tmp.newFolder("s" + cross), dst = tmp.newFolder("d" + cross);
            write(src, "a/b/c.txt", "hello");
            Transfer.Result r = run(fs, cross ? new OtherFs() : fs, true, Conflicts.Choice.SKIP,
                    new File(src, "a"), dst);
            assertTrue(r.errors.toString(), r.errors.isEmpty());
            assertFalse(new File(src, "a").exists());
            assertEquals("hello", read(new File(dst, "a/b/c.txt")));
        }
    }

    /** Behaves like a move between two volumes, where renaming fails. */
    @Test public void moveThatCannotRenameReportsATotal() throws IOException {
        File src = tmp.newFolder("src"), dst = tmp.newFolder("dst");
        write(src, "a/one", "12345");
        write(src, "b", "123");
        OtherFs volumes = new OtherFs() {
            @Override public void rename(String a, String b) throws IOException {
                if (!new File(a).getName().endsWith(".part")) throw new IOException("cross-device");
                super.rename(a, b);
            }
        };
        Progress p = new Progress();
        Transfer.Result r = new Transfer(volumes, volumes, true, always(Conflicts.Choice.SKIP), p)
                .run(Arrays.asList(new File(src, "a").getPath(), new File(src, "b").getPath()), dst.getPath());
        assertTrue(r.errors.toString(), r.errors.isEmpty());
        assertEquals(8, p.totalBytes());
        assertEquals(8, p.doneBytes());
        assertEquals(0, src.list().length);
    }

    @Test public void skippedFilesSurviveAMove() throws IOException {
        File src = tmp.newFolder("src"), dst = tmp.newFolder("dst");
        write(src, "a/same.txt", "new");
        write(src, "a/free.txt", "free");
        write(dst, "a/same.txt", "old");
        Transfer.Result r = run(fs, fs, true, Conflicts.Choice.SKIP, new File(src, "a"), dst);
        assertEquals(1, r.skipped);
        assertEquals("new", read(new File(src, "a/same.txt")));
        assertEquals("old", read(new File(dst, "a/same.txt")));
        assertFalse(new File(src, "a/free.txt").exists());
    }

    @Test public void replaceAndKeepBoth() throws IOException {
        File src = tmp.newFolder("src"), dst = tmp.newFolder("dst");
        File f = write(src, "x.txt", "new");
        write(dst, "x.txt", "old");
        run(fs, fs, false, Conflicts.Choice.KEEP_BOTH, f, dst);
        assertEquals("old", read(new File(dst, "x.txt")));
        assertEquals("new", read(new File(dst, "x (1).txt")));
        run(fs, fs, true, Conflicts.Choice.REPLACE, f, dst);
        assertEquals("new", read(new File(dst, "x.txt")));
        assertFalse(f.exists());
        noPartFiles(dst);
    }

    @Test public void fileNeverReplacesFolder() throws IOException {
        File src = tmp.newFolder("src"), dst = tmp.newFolder("dst");
        File f = write(src, "thing", "file");
        write(dst, "thing/keep.txt", "keep");
        Transfer.Result r = run(fs, fs, true, Conflicts.Choice.REPLACE, f, dst);
        assertEquals(1, r.skipped);
        assertTrue(f.exists());
        assertEquals("keep", read(new File(dst, "thing/keep.txt")));
    }

    @Test public void refusesFolderIntoItself() throws IOException {
        File src = tmp.newFolder("src");
        write(src, "a/b/c.txt", "x");
        for (boolean move : new boolean[] {false, true}) {
            Transfer.Result r = run(fs, fs, move, Conflicts.Choice.REPLACE,
                    new File(src, "a"), new File(src, "a/b"));
            assertEquals(1, r.errors.size());
            assertTrue(new File(src, "a/b/c.txt").exists());
        }
    }

    @Test public void sameFolderMoveDoesNothingAndCopyDuplicates() throws IOException {
        File src = tmp.newFolder("src");
        File f = write(src, "x.txt", "data");
        run(fs, fs, true, Conflicts.Choice.REPLACE, f, src);
        assertEquals("data", read(f));
        run(fs, fs, false, Conflicts.Choice.REPLACE, f, src);
        assertEquals("data", read(new File(src, "x (1).txt")));
    }

    @Test public void sameFolderThroughTwoConnectionsLosesNothing() throws IOException {
        File src = tmp.newFolder("src");
        File f = write(src, "x.txt", "precious");
        run(fs, new OtherFs(), true, Conflicts.Choice.REPLACE, f, src);
        assertEquals("precious", read(f));
        noPartFiles(src);
    }

    @Test public void cancelLeavesSourceAndNoPartialFile() throws IOException {
        File src = tmp.newFolder("src"), dst = tmp.newFolder("dst");
        File f = new File(src, "big.bin");
        Files.write(f.toPath(), new byte[2_000_000]);
        Progress p = new Progress() {
            @Override protected void changed() {
                if (doneBytes() > 0) cancel();
            }
        };
        Transfer.Result r = new Transfer(fs, new OtherFs(), true, always(Conflicts.Choice.SKIP), p)
                .run(Collections.singletonList(f.getPath()), dst.getPath());
        assertTrue(r.cancelled);
        assertTrue(f.exists());
        assertEquals(0, dst.list().length);
    }

    @Test public void deleteDoesNotFollowLinks() throws IOException {
        File root = tmp.newFolder("root"), outside = tmp.newFolder("outside");
        write(outside, "keep.txt", "keep");
        write(root, "d/file", "x");
        Files.createSymbolicLink(new File(root, "d/link").toPath(), outside.toPath());
        Tree.delete(fs, new File(root, "d").getPath(), new Progress());
        assertFalse(new File(root, "d").exists());
        assertTrue(new File(outside, "keep.txt").exists());
    }

    @Test public void trashAndRestore() throws IOException {
        File volume = tmp.newFolder("vol");
        File f = write(volume, "dir/a.txt", "a");
        Trash.move(f.getPath(), volume.getPath());
        assertFalse(f.exists());
        write(volume, "dir/a.txt", "newer");
        List<Trash.Item> items = Trash.list(volume.getPath());
        assertEquals(1, items.size());
        assertEquals(f.getPath(), items.get(0).originalPath);
        String restored = Trash.restore(items.get(0));
        assertEquals("a", read(new File(restored)));
        assertEquals("newer", read(f));
        assertTrue(Trash.list(volume.getPath()).isEmpty());
    }

    @Test(expected = IOException.class) public void cannotTrashTheVolume() throws IOException {
        File volume = tmp.newFolder("vol");
        Trash.move(volume.getPath(), volume.getPath());
    }

    @Test public void unsafePathsRejected() {
        assertNull(PathUtil.safeSegments("../x"));
        assertNull(PathUtil.safeSegments("a/..\\..\\x"));
        assertNull(PathUtil.safeSegments("/"));
        assertEquals(Arrays.asList("etc", "passwd"), PathUtil.safeSegments("/etc/./passwd"));
    }

    @Test public void sorting() {
        List<Entry> list = new ArrayList<>(Arrays.asList(
                new Entry("file10", false, 1, 3), new Entry("File2", false, 5, 1),
                new Entry("zdir", true, 0, 2)));
        list.sort(Sorter.comparator(Sorter.Key.NAME, true));
        assertEquals("zdir", list.get(0).name);
        assertEquals("File2", list.get(1).name);
        list.sort(Sorter.comparator(Sorter.Key.SIZE, false));
        assertEquals("zdir", list.get(0).name);
        assertEquals("File2", list.get(1).name);
        list.sort(Sorter.comparator(Sorter.Key.DATE, false));
        assertEquals("file10", list.get(1).name);
    }

    @Test public void gridGeometry() {
        Layout g = Layout.grid(430, 100, 100, 10, 10);
        assertEquals(3, g.columns);
        assertEquals(-1, g.indexAt(5, 50));
        assertEquals(0, g.indexAt(15, 15));
        assertEquals(4, g.indexAt(g.left(1) + 1, g.top(4) + 1));
        assertEquals(Arrays.asList(0, 1, 3, 4), g.intersecting(g.left(1) + 5, g.top(3) + 5, 15, 15));
        assertEquals(Layout.EDGE, g.navigate(3, Layout.LEFT));
        assertEquals(9, g.navigate(7, Layout.DOWN));
        assertEquals(Layout.EDGE, g.navigate(9, Layout.DOWN));
        assertEquals(Layout.EDGE, g.navigate(9, Layout.RIGHT));
        assertTrue(g.scrollToShow(9, 0, 200) > 0);
        Layout list = Layout.list(400, 20, 5);
        assertEquals(2, list.indexAt(399, 45));
        assertEquals(-1, list.indexAt(10, 101));
        assertEquals(Layout.EDGE, list.navigate(2, Layout.RIGHT));
        assertTrue(list.intersecting(0, 200, 400, 300).isEmpty());
    }

    @Test public void selection() {
        List<Entry> items = new ArrayList<>();
        for (int i = 0; i < 6; i++) items.add(new Entry("f" + i, false, 1, 1));
        Selection s = new Selection();
        s.setItems(items);
        assertEquals(1, s.targets().size());
        s.click(1, false, false);
        s.click(3, false, true);
        assertEquals(3, s.count());
        s.click(5, true, false);
        assertEquals(4, s.count());
        s.box(new LinkedHashSet<>(), Arrays.asList(0, 1));
        assertEquals(2, s.count());
        List<Entry> reversed = new ArrayList<>(items);
        Collections.reverse(reversed);
        s.setItems(reversed);
        assertTrue(s.isSelected(5));
        s.clear();
        s.toggle(0);
        s.moveTo(2, false);
        s.toggle(2);
        assertEquals(2, s.count());
    }

    @Test public void json() {
        Map<String, Object> m = Json.object(Json.parse(Json.write(
                Json.map("a", "q\"\\\n\u0001é", "b", 12345678901L, "c", Arrays.asList(true, null)))));
        assertEquals("q\"\\\n\u0001é", m.get("a"));
        assertEquals(12345678901L, Json.number(m, "b", 0));
        assertEquals(Arrays.asList(true, null), m.get("c"));
    }

    @Test(expected = IllegalArgumentException.class) public void deepJsonRejected() {
        char[] deep = new char[100000];
        Arrays.fill(deep, '[');
        Json.parse(new String(deep));
    }
}
