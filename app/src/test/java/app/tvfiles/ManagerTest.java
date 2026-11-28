package app.tvfiles;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import app.tvfiles.core.Checksums;
import app.tvfiles.core.Compare;
import app.tvfiles.core.Entry;
import app.tvfiles.core.Format;
import app.tvfiles.core.LocalFs;
import app.tvfiles.core.Progress;
import app.tvfiles.core.Selection;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class ManagerTest {
    @Rule public final TemporaryFolder temp = new TemporaryFolder();

    private static Entry file(String name, long size, long modified) {
        return new Entry(name, false, size, modified);
    }

    @Test public void checksumsOfKnownText() throws IOException {
        Map<String, String> sums = Checksums.of(
                new ByteArrayInputStream("abc".getBytes(StandardCharsets.US_ASCII)), new Progress());
        assertEquals("[CRC32, MD5, SHA-1, SHA-256]", sums.keySet().toString());
        assertEquals("352441c2", sums.get("CRC32"));
        assertEquals("900150983cd24fb0d6963f7d28e17f72", sums.get("MD5"));
        assertEquals("a9993e364706816aba3e25717850c26c9cd0d89d", sums.get("SHA-1"));
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", sums.get("SHA-256"));
    }

    @Test public void kindsAndSizes() {
        assertEquals("PNG image (.png)", Format.kind(file("a.PNG", 1, 0)));
        assertEquals("ZIP archive (.zip)", Format.kind(file("a.zip", 1, 0)));
        assertEquals("BIN file (.bin)", Format.kind(file("scph1001.bin", 1, 0)));
        assertEquals("File", Format.kind(file("README", 1, 0)));
        assertEquals("File folder", Format.kind(new Entry("roms", true, 0, 0)));
        assertEquals("1 byte", Format.exactSize(1));
        assertEquals("1.5 KB (1,536 bytes)", Format.exactSize(1536));
    }

    @Test public void comparingItems() {
        Entry a = file("a", 10, 100_000);
        assertEquals(Compare.State.ONLY_HERE, Compare.state(a, null));
        assertEquals(Compare.State.SAME, Compare.state(a, file("a", 10, 101_000)));
        assertEquals(Compare.State.NEWER, Compare.state(a, file("a", 10, 50_000)));
        assertEquals(Compare.State.OLDER, Compare.state(a, file("a", 12, 500_000)));
        assertEquals(Compare.State.DIFFERENT, Compare.state(a, file("a", 12, 100_000)));
        assertEquals(Compare.State.DIFFERENT, Compare.state(a, new Entry("a", true, 0, 0)));
        assertTrue(Compare.State.ONLY_HERE.worthCopying() && !Compare.State.OLDER.worthCopying());

        List<Entry> there = Arrays.asList(file("Game.SFC", 1, 0), file("x", 1, 0), file("X", 2, 0));
        Map<String, Entry> pairs = Compare.match(
                Arrays.asList(file("game.sfc", 1, 0), file("X", 2, 0), file("other", 1, 0)), there);
        assertEquals("Game.SFC", pairs.get("game.sfc").name);
        assertEquals("an exact name wins", "X", pairs.get("X").name);
        assertEquals(2, pairs.size());
    }

    private static void write(File f, String text, long time) throws IOException {
        f.getParentFile().mkdirs();
        Files.write(f.toPath(), text.getBytes(StandardCharsets.UTF_8));
        assertTrue(f.setLastModified(time));
    }

    @Test public void comparingFolders() throws IOException {
        File a = temp.newFolder("a"), b = temp.newFolder("b");
        write(new File(a, "deep/er/file"), "one", 1_000_000_000L);
        write(new File(b, "Deep/er/file"), "one", 1_000_000_000L);
        write(new File(a, ".hidden"), "x", 1_000_000_000L);
        // Case-insensitive matching must also follow the other side's spelling downwards.
        LocalFs fs = new LocalFs();
        assertEquals(Compare.State.SAME,
                Compare.folders(fs, a.getPath(), fs, b.getPath(), false, 100, new Progress()));
        assertEquals(Compare.State.FOLDER_DIFFERS,
                Compare.folders(fs, a.getPath(), fs, b.getPath(), true, 100, new Progress()));
        assertEquals(Compare.State.UNKNOWN,
                Compare.folders(fs, a.getPath(), fs, b.getPath(), false, 2, new Progress()));
        write(new File(b, "Deep/er/file"), "changed", 1_000_000_000L);
        assertEquals(Compare.State.FOLDER_DIFFERS,
                Compare.folders(fs, a.getPath(), fs, b.getPath(), false, 100, new Progress()));
        assertEquals(Compare.State.UNKNOWN, Compare.folders(fs, a.getPath(), fs,
                new File(b, "missing").getPath(), false, 100, new Progress()));
    }

    @Test public void selectingByName() {
        Selection s = new Selection();
        List<Entry> items = new ArrayList<>(Arrays.asList(file("a", 1, 0), file("b", 1, 0), file("c", 1, 0)));
        s.setItems(items);
        s.select(Arrays.asList("c", "b", "gone"));
        assertEquals(2, s.count());
        assertEquals(1, s.cursor());
        assertTrue(s.marking());
        s.select(new ArrayList<>());
        assertEquals(0, s.count());
        assertTrue(!s.marking());
    }
}
