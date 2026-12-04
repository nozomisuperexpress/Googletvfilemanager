package app.tvfiles;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import app.tvfiles.core.Entry;
import app.tvfiles.core.Format;
import app.tvfiles.core.Loc;
import app.tvfiles.core.LocalFs;
import app.tvfiles.core.Progress;
import app.tvfiles.core.Sizes;
import app.tvfiles.core.Sorter;
import app.tvfiles.core.Trash;
import app.tvfiles.core.Usage;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class UsageTest {
    @Rule public final TemporaryFolder temp = new TemporaryFolder();

    private final LocalFs fs = new LocalFs();

    private static void file(File f, int length) throws IOException {
        f.getParentFile().mkdirs();
        Files.write(f.toPath(), new byte[length]);
    }

    private File drive() throws IOException {
        File drive = temp.newFolder("drive");
        file(new File(drive, "Movies/a.mkv"), 5000);
        file(new File(drive, "Movies/extras/b.mp4"), 300);
        file(new File(drive, "roms/game.sfc"), 200);
        file(new File(drive, "note.txt"), 10);
        file(new File(drive, Trash.DIR + "/x/data/old.apk"), 70);
        new File(drive, "empty").mkdir();
        File outside = temp.newFolder("outside");
        file(new File(outside, "big.bin"), 100_000);
        Files.createSymbolicLink(new File(drive, "away").toPath(), outside.toPath());
        return drive;
    }

    @Test public void measuringAFolderAndEverythingInIt() throws IOException {
        File drive = drive();
        Usage.Folder all = Usage.scan(fs, drive.getPath(), new Progress());
        assertEquals(5580, all.bytes);
        assertEquals(0, all.unreadable);
        Usage.Folder movies = all.find("Movies");
        assertEquals(5300, movies.bytes);
        // Two files and the folder holding one of them.
        assertEquals(3, movies.items());
        assertEquals("3 items · 5.2 KB", Format.folder(movies));
        assertEquals(300, all.find("/Movies/extras").bytes);
        assertEquals(0, all.find("empty").items());
        // A link is listed but what it leads to isn't counted.
        assertEquals(0, all.find("away").bytes);
        assertNull(all.find("Movies/missing"));
        assertEquals(5300, all.types[Usage.type("x.mkv")]);
        assertEquals(70, all.types[Usage.type("x.apk")]);
        assertEquals(200, all.types[Usage.type("x.SFC")]);
    }

    @Test public void thePartsOfADriveAddUpToItsSize() throws IOException {
        File drive = drive();
        Usage.Folder all = Usage.scan(fs, drive.getPath(), new Progress());
        List<Usage.Part> parts = Usage.parts(all, fs.list(drive.getPath()), 10_000, 3000);
        assertEquals("Movies", parts.get(0).name);
        assertEquals("roms", parts.get(1).name);
        long sum = 0;
        List<String> kinds = new ArrayList<>();
        for (Usage.Part p : parts) {
            sum += p.bytes;
            kinds.add(p.kind);
        }
        assertEquals(10_000, sum);
        assertTrue(kinds.contains(Usage.Part.TRASH));
        assertEquals(Usage.Part.FREE, kinds.get(kinds.size() - 1));
        assertEquals(Usage.Part.SYSTEM, kinds.get(kinds.size() - 2));
        for (Usage.Part p : Usage.parts(all, fs.list(drive.getPath()), -1, -1)) {
            assertTrue(!p.kind.equals(Usage.Part.FREE) && !p.kind.equals(Usage.Part.SYSTEM));
        }
    }

    @Test public void sortingByMeasuredSize() {
        List<Entry> list = new ArrayList<>(Arrays.asList(new Entry("small", true, 0, 0),
                new Entry("large", true, 0, 0)));
        list.sort(Sorter.comparator(Sorter.Key.SIZE, false, e -> e.name.equals("large") ? 9 : 1));
        assertEquals("large", list.get(0).name);
    }

    private static void await(Sizes sizes, Loc folder) throws InterruptedException {
        for (int i = 0; i < 500 && !sizes.fresh(folder); i++) Thread.sleep(10);
        assertTrue(sizes.fresh(folder));
    }

    @Test public void sizesAreRememberedAndMeasuredAgainAfterChanges() throws Exception {
        File drive = drive();
        Sizes sizes = new Sizes(id -> fs);
        try {
            Loc top = new Loc(LocalFs.ID, drive.getPath());
            assertNull(sizes.get(top));
            sizes.want(Collections.singletonList(top));
            await(sizes, top);
            // Folders inside are known from the same measurement.
            Loc extras = top.child("Movies").child("extras");
            assertEquals(300, sizes.get(extras).bytes);
            file(new File(drive, "Movies/extras/c.mp4"), 40);
            sizes.invalidate();
            assertNotNull(sizes.get(extras));
            assertTrue(!sizes.fresh(extras));
            sizes.want(Collections.singletonList(extras));
            await(sizes, extras);
            assertEquals(340, sizes.get(extras).bytes);
            sizes.want(Collections.singletonList(top));
            await(sizes, top);
            assertEquals(5620, sizes.get(top).bytes);
        } finally {
            sizes.close();
        }
    }
}
