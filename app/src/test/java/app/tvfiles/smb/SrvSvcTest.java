package app.tvfiles.smb;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.List;
import org.junit.Test;

public class SrvSvcTest {

    private static void string(ByteBuffer b, String s) {
        byte[] text = (s + "\0").getBytes(StandardCharsets.UTF_16LE);
        b.putInt(s.length() + 1).putInt(0).putInt(s.length() + 1).put(text);
        b.position((b.position() + 3) & ~3);
    }

    private static byte[] stub(String[] names, int[] types, int error) {
        ByteBuffer b = ByteBuffer.allocate(2000).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(1).putInt(1).putInt(0x20000).putInt(names.length).putInt(0x20004).putInt(names.length);
        for (int type : types) b.putInt(1).putInt(type).putInt(2);
        for (String name : names) {
            string(b, name);
            string(b, "");
        }
        b.putInt(names.length).putInt(0x20008).putInt(0).putInt(error);
        return Arrays.copyOf(b.array(), b.position());
    }

    private static byte[] pdu(int type, int flags, byte[] body, int from, int to) {
        ByteBuffer b = ByteBuffer.allocate(24 + to - from).order(ByteOrder.LITTLE_ENDIAN);
        b.put((byte) 5).put((byte) 0).put((byte) type).put((byte) flags).putInt(0x10);
        b.putShort((short) b.capacity()).putShort((short) 0).putInt(2).putLong(0);
        b.put(body, from, to - from);
        return b.array();
    }

    @Test public void readsAFragmentedList() throws IOException {
        byte[] stub = stub(new String[] {"Media", "C$", "Printer"}, new int[] {0, 0x80000000, 1}, 0);
        ArrayDeque<byte[]> replies = new ArrayDeque<>();
        replies.add(pdu(12, 3, new byte[40], 0, 40));
        byte[] first = pdu(2, 1, stub, 0, 50);
        // The first fragment arrives in two reads.
        replies.add(Arrays.copyOf(first, 20));
        replies.add(Arrays.copyOfRange(first, 20, first.length));
        replies.add(pdu(2, 2, stub, 50, stub.length));
        List<SrvSvc.Share> shares = SrvSvc.list(new SrvSvc.Pipe() {
            @Override public void write(byte[] message) { }
            @Override public byte[] read() { return replies.poll(); }
        }, "pc");
        assertEquals(3, shares.size());
        assertEquals("Media", shares.get(0).name);
        assertTrue(shares.get(0).browsable());
        assertTrue(!shares.get(1).browsable() && !shares.get(2).browsable());
    }

    @Test(expected = IOException.class) public void reportsAccessDenied() throws IOException {
        SrvSvc.parse(stub(new String[0], new int[0], 5));
    }

    @Test(expected = IOException.class) public void rejectsTruncatedReplies() throws IOException {
        SrvSvc.parse(Arrays.copyOf(stub(new String[] {"a"}, new int[] {0}, 0), 20));
    }

    @Test public void requestSizes() {
        assertEquals(72, SrvSvc.bind().length);
        byte[] r = SrvSvc.request("ab");
        assertEquals(r.length, (r[8] & 255) | ((r[9] & 255) << 8));
        assertEquals(0, r.length % 4);
    }
}
