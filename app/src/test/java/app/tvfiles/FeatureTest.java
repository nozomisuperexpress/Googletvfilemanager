package app.tvfiles;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import app.tvfiles.core.Conflicts;
import app.tvfiles.core.Entry;
import app.tvfiles.core.Finder;
import app.tvfiles.core.History;
import app.tvfiles.core.Loc;
import app.tvfiles.core.LocalFs;
import app.tvfiles.core.Progress;
import app.tvfiles.core.Rate;
import app.tvfiles.core.Selection;
import app.tvfiles.core.Sorter;
import app.tvfiles.core.Transfer;
import app.tvfiles.core.Trash;
import app.tvfiles.core.Undo;
import app.tvfiles.core.Virtual;
import app.tvfiles.localsend.Transfers;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class FeatureTest {
    @Rule public TemporaryFolder tmp = new TemporaryFolder();
    private final LocalFs fs = new LocalFs();

    /** A second storage, so that moves must copy. */
    private static final class OtherFs implements app.tvfiles.core.Fs {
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

    private static File write(File root, String path, String text) throws IOException {
        File f = new File(root, path);
        f.getParentFile().mkdirs();
        Files.write(f.toPath(), text.getBytes(StandardCharsets.UTF_8));
        return f;
    }

    private static String read(File root, String path) throws IOException {
        return new String(Files.readAllBytes(new File(root, path).toPath()), StandardCharsets.UTF_8);
    }

    private static Conflicts always(Conflicts.Choice c) {
        return (name, existing, incoming, canReplace) -> new Conflicts.Decision(c, true);
    }

    private static List<String> paths(File root, String... names) {
        List<String> out = new ArrayList<>();
        for (String n : names) out.add(new File(root, n).getPath());
        return out;
    }

    private void moveAndUndo(app.tvfiles.core.Fs to) throws IOException {
        File src = tmp.newFolder(), dst = tmp.newFolder();
        write(src, "folder/a", "a");
        write(src, "folder/deep/b", "bb");
        new File(src, "folder/empty").mkdir();
        write(src, "file", "new");
        write(dst, "file", "old");
        write(dst, "folder/kept", "kept");
        Transfer.Result r = new Transfer(fs, to, true, always(Conflicts.Choice.KEEP_BOTH), new Progress())
                .run(paths(src, "folder", "file"), dst.getPath());
        assertTrue(r.errors.toString(), r.errors.isEmpty());
        assertEquals(0, src.list().length);
        assertEquals("new", read(dst, "file (1)"));

        List<String> errors = Undo.move("Move", fs, to, r.journal).undo(new Progress());
        assertTrue(errors.toString(), errors.isEmpty());
        assertEquals("a", read(src, "folder/a"));
        assertEquals("bb", read(src, "folder/deep/b"));
        assertTrue(new File(src, "folder/empty").isDirectory());
        assertEquals("new", read(src, "file"));
        // What was already there stays, and nothing the move added is left behind.
        assertEquals("old", read(dst, "file"));
        assertEquals("kept", read(dst, "folder/kept"));
        assertEquals(Arrays.asList("file", "folder"), sorted(dst.list()));
        assertEquals(Collections.singletonList("kept"), sorted(new File(dst, "folder").list()));
    }

    private static List<String> sorted(String[] names) {
        Arrays.sort(names);
        return Arrays.asList(names);
    }

    @Test public void undoesAMoveByRename() throws IOException { moveAndUndo(fs); }

    @Test public void undoesAMoveByCopy() throws IOException { moveAndUndo(new OtherFs()); }

    @Test public void undoNeverOverwrites() throws IOException {
        File src = tmp.newFolder(), dst = tmp.newFolder();
        write(src, "f", "moved");
        Transfer.Result r = new Transfer(fs, fs, true, always(Conflicts.Choice.SKIP), new Progress())
                .run(paths(src, "f"), dst.getPath());
        write(src, "f", "newer");
        List<String> errors = Undo.move("Move", fs, fs, r.journal).undo(new Progress());
        assertEquals(1, errors.size());
        assertEquals("newer", read(src, "f"));
        assertEquals("moved", read(dst, "f"));
    }

    @Test public void replacingIsRecorded() throws IOException {
        File src = tmp.newFolder(), dst = tmp.newFolder();
        write(src, "f", "new");
        write(dst, "f", "old");
        Transfer.Result r = new Transfer(fs, fs, true, always(Conflicts.Choice.REPLACE), new Progress())
                .run(paths(src, "f"), dst.getPath());
        assertTrue(r.journal.replaced);
        assertEquals(1, r.journal.moved.size());
    }

    @Test public void undoesRenameAndTrash() throws IOException {
        File root = tmp.newFolder();
        write(root, "new", "1");
        Undo.rename(fs, new File(root, "old").getPath(), new File(root, "new").getPath()).undo(new Progress());
        assertEquals("1", read(root, "old"));
        Trash.Item item = Trash.move(new File(root, "old").getPath(), root.getPath());
        assertFalse(new File(root, "old").exists());
        assertTrue(Undo.trash("Trash", Collections.singletonList(item)).undo(new Progress()).isEmpty());
        assertEquals("1", read(root, "old"));
        assertTrue(Trash.list(root.getPath()).isEmpty());
    }

    @Test public void movingOutOfTheTrashClearsItsRecord() throws IOException {
        File root = tmp.newFolder(), out = tmp.newFolder();
        write(root, "x", "1");
        Trash.Item item = Trash.move(new File(root, "x").getPath(), root.getPath());
        assertTrue(Trash.isTopItem(item.file.getPath()));
        assertFalse(Trash.isTopItem(item.originalPath));
        Trash.forgetMoved(item.file.getPath());
        assertTrue("kept while the file is there", item.holder.exists());
        new Transfer(fs, fs, true, always(Conflicts.Choice.SKIP), new Progress())
                .run(Collections.singletonList(item.file.getPath()), out.getPath());
        Trash.forgetMoved(item.file.getPath());
        assertFalse(item.holder.exists());
    }

    @Test public void searches() throws IOException {
        File root = tmp.newFolder();
        write(root, "Holiday.jpg", "");
        write(root, "a/b/holiday notes.txt", "");
        write(root, "a/.hidden/holiday", "");
        write(root, "a/other.jpg", "");
        write(root, Trash.DIR + "/x/data/holiday", "");
        List<Entry> found = new ArrayList<>();
        Loc base = new Loc("local", root.getPath());
        Finder.run(fs, base, "HOLIDAY", false, new Progress(), found::addAll);
        assertEquals(2, found.size());
        assertEquals("Holiday.jpg", found.get(0).title());
        assertEquals(new File(root, "a/b").getPath(), found.get(1).note);
        assertEquals(new File(root, "a/b/holiday notes.txt").getPath(), found.get(1).at(base).path);
        found.clear();
        Finder.run(fs, base, "*.jpg", false, new Progress(), found::addAll);
        assertEquals(2, found.size());
        found.clear();
        Finder.run(fs, base, "holiday", true, new Progress(), found::addAll);
        assertEquals(3, found.size());
    }

    @Test public void gatheredItemsWithOneNameStaySeparate() {
        Entry a = Entry.gathered(new Loc("local", "/b/f10"), "f10", "/b", false, 1, 0, false);
        Entry b = Entry.gathered(new Loc("local", "/a/f2"), "f2", "/a", false, 1, 0, false);
        Entry c = Entry.gathered(new Loc("local", "/c/f2"), "f2", "/c", false, 1, 0, false);
        List<Entry> items = new ArrayList<>(Arrays.asList(a, b, c));
        items.sort(Sorter.comparator(Sorter.Key.NAME, true));
        assertEquals("f2", items.get(0).title());
        assertEquals("f10", items.get(2).title());
        Selection s = new Selection();
        s.setItems(items);
        s.toggle(0);
        assertEquals(1, s.targets().size());
    }

    @Test public void contextMenuSelection() {
        Selection s = new Selection();
        List<Entry> items = new ArrayList<>();
        for (String n : new String[] {"a", "b", "c"}) items.add(new Entry(n, false, 0, 0));
        s.setItems(items);
        s.toggle(0);
        s.toggle(1);
        s.context(0);
        assertEquals(2, s.count());
        assertEquals(0, s.cursor());
        s.context(2);
        assertEquals(1, s.count());
        assertEquals("c", s.targets().get(0).name);
        s.context(-1);
        assertEquals(0, s.count());
    }

    @Test public void virtualLocations() {
        Loc base = new Loc("smb-1", "/a|b");
        Loc search = Virtual.search(base, "x | y");
        assertTrue(Virtual.isSearch(search) && Virtual.isVirtual(search));
        assertEquals(base, Virtual.base(search));
        assertEquals("x | y", Virtual.query(search));
        assertFalse(Virtual.isVirtual(base));
        assertTrue(Virtual.insideTrash(new Loc("local", "/s/" + Trash.DIR + "/1/data/x")));
        assertFalse(Virtual.insideTrash(new Loc("local", "/s/x" + Trash.DIR)));
    }

    @Test public void history() {
        History h = new History();
        Loc a = new Loc("local", "/a"), b = new Loc("local", "/b"), c = new Loc("local", "/c");
        assertNull(h.back(a));
        h.visit(a);
        h.visit(b);
        assertEquals(b, h.back(c));
        assertEquals(c, h.forward(b));
        assertEquals(b, h.back(c));
        h.visit(b);
        assertFalse(h.canGoForward());
    }

    @Test public void speed() {
        Rate r = new Rate();
        r.sample(0, 0);
        assertEquals(-1, r.secondsLeft(0, 100));
        r.sample(1000, 500);
        assertEquals(500, r.perSecond());
        assertEquals(3, r.secondsLeft(500, 2000));
        assertEquals("1 min 5 s", Rate.time(65));
    }

    @Test public void transferHistorySurvivesSaving() {
        Transfers t = new Transfers();
        Transfers.Record r = t.add(true, "Laptop", "AB", "10.0.0.2", 5);
        for (int i = 0; i < 150; i++) {
            Transfers.File f = new Transfers.File("f" + i, 2, "/s/f" + i);
            if (i < 120) f.state = Transfers.State.DONE;
            r.files.add(f);
        }
        t.add(false, "Phone", "CD", "10.0.0.3", 6);
        r.finish(Transfers.State.FAILED, "lost");
        Transfers again = new Transfers();
        again.load(t.save());
        assertEquals("running transfers are not saved", 1, again.list().size());
        Transfers.Record saved = again.list().get(0);
        assertEquals("lost", saved.problem);
        assertEquals(50, saved.omitted);
        assertEquals(30, saved.count(Transfers.State.FAILED));
        assertNotNull(saved.files.get(0).source);
        again.load("nonsense");
        assertTrue(again.list().isEmpty());
    }
}
