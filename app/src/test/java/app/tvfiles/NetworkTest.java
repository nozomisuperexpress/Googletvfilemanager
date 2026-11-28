package app.tvfiles;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import app.tvfiles.core.Entry;
import app.tvfiles.smb.ShareList;
import app.tvfiles.smb.SmbFs;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.Test;

/**
 * Talks to a real Samba server. It runs on GitHub, where the workflow starts one and sets
 * SMB_TEST_HOST; elsewhere it is skipped.
 */
public class NetworkTest {
    private final String host = System.getenv("SMB_TEST_HOST");

    @Test public void listsShares() throws Exception {
        assumeTrue(host != null);
        List<String> shares = ShareList.of(SmbFs.hostName(host), SmbFs.port(host), "tv", "secret", "");
        assertTrue(shares.toString(), shares.contains("media"));
        assertTrue(shares.toString(), shares.contains("A share with a longer name"));
        assertTrue("hidden shares are left out: " + shares, !shares.contains("hidden$"));
        assertEquals(shares.toString(), 2, shares.size());
    }

    @Test public void worksWithFilesOnAShare() throws Exception {
        assumeTrue(host != null);
        SmbFs fs = new SmbFs("smb-test", host, "media", "tv", "secret", "", null);
        try {
            fs.mkdir("/dir");
            try (OutputStream out = fs.openWrite("/dir/a")) {
                out.write("hello".getBytes(StandardCharsets.UTF_8));
            }
            Entry a = fs.stat("/dir/a");
            assertEquals(5, a.size);
            try (InputStream in = fs.openRead("/dir/a")) {
                byte[] b = new byte[16];
                assertEquals(5, in.read(b));
            }
            fs.rename("/dir/a", "/dir/b");
            assertEquals("b", fs.list("/dir").get(0).name);
            assertTrue(fs.freeSpace("/dir") > 0);
            fs.delete("/dir/b");
            fs.delete("/dir");
            assertEquals(null, fs.stat("/dir"));
        } finally {
            fs.close();
        }
    }

    @Test public void findsTheNewAddressOfAMovedComputer() throws Exception {
        assumeTrue(host != null);
        SmbFs fs = new SmbFs("smb-moved", "127.0.0.1:1", "media", "tv", "secret", "", () -> host);
        try {
            fs.list("/");
        } finally {
            fs.close();
        }
    }
}
