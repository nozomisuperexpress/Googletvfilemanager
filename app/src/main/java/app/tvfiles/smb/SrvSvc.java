package app.tvfiles.smb;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Just enough of the Windows "server service" protocol (DCE/RPC, MS-SRVS NetrShareEnum)
 * to list the folders a computer shares.
 */
public final class SrvSvc {
    /** The server end of the srvsvc named pipe. */
    public interface Pipe {
        void write(byte[] message) throws IOException;
        /** Reads the next piece of the reply. */
        byte[] read() throws IOException;
    }

    public static final class Share {
        public final String name;
        public final int type;
        public final String remark;
        Share(String name, int type, String remark) {
            this.name = name;
            this.type = type;
            this.remark = remark;
        }

        /** An ordinary shared folder, not a printer or a hidden administrative share. */
        public boolean browsable() {
            return (type & 0x0FFFFFFF) == 0 && !name.endsWith("$");
        }
    }

    private static final int REQUEST = 0, RESPONSE = 2, FAULT = 3, BIND = 11, BIND_ACK = 12;
    private static final int FIRST = 1, LAST = 2;
    private static final int OP_SHARE_ENUM = 15;
    private static final int MAX_REPLY = 4 * 1024 * 1024;

    private SrvSvc() {}

    public static List<Share> list(Pipe pipe, String server) throws IOException {
        pipe.write(bind());
        byte[] ack = pdu(pipe);
        if ((ack[2] & 255) != BIND_ACK) throw new IOException("The computer refused to list its shares");
        pipe.write(request(server));
        ByteArrayOutputStream stub = new ByteArrayOutputStream();
        while (true) {
            byte[] reply = pdu(pipe);
            int type = reply[2] & 255;
            if (type == FAULT) throw new IOException("The computer refused to list its shares");
            if (type != RESPONSE || reply.length < 24) throw new IOException("Unreadable reply");
            stub.write(reply, 24, reply.length - 24);
            if (stub.size() > MAX_REPLY) throw new IOException("Reply too large");
            if ((reply[3] & LAST) != 0) break;
        }
        return parse(stub.toByteArray());
    }

    /** Collects one complete protocol unit, which may arrive in pieces. */
    private static byte[] pdu(Pipe pipe) throws IOException {
        byte[] all = new byte[0];
        int length = 16;
        while (all.length < length) {
            byte[] more = pipe.read();
            if (more == null || more.length == 0) throw new IOException("The connection closed early");
            int old = all.length;
            all = Arrays.copyOf(all, old + more.length);
            System.arraycopy(more, 0, all, old, more.length);
            if (all.length >= 16) {
                length = (all[8] & 255) | ((all[9] & 255) << 8);
                if (length < 16) throw new IOException("Unreadable reply");
            }
        }
        return all.length == length ? all : Arrays.copyOf(all, length);
    }

    private static ByteBuffer header(int type, int length, int callId) {
        ByteBuffer b = ByteBuffer.allocate(length).order(ByteOrder.LITTLE_ENDIAN);
        b.put((byte) 5).put((byte) 0).put((byte) type).put((byte) (FIRST | LAST));
        b.put((byte) 0x10).put((byte) 0).put((byte) 0).put((byte) 0); // Little-endian data.
        b.putShort((short) length).putShort((short) 0).putInt(callId);
        return b;
    }

    private static void uuid(ByteBuffer b, int a, int c, int d, long rest) {
        b.putInt(a).putShort((short) c).putShort((short) d);
        for (int shift = 56; shift >= 0; shift -= 8) b.put((byte) (rest >>> shift));
    }

    static byte[] bind() {
        ByteBuffer b = header(BIND, 72, 1);
        b.putShort((short) 4280).putShort((short) 4280).putInt(0);
        b.put((byte) 1).put((byte) 0).putShort((short) 0); // One context.
        b.putShort((short) 0).put((byte) 1).put((byte) 0);
        uuid(b, 0x4b324fc8, 0x1670, 0x01d3, 0x12785a47bf6ee188L); // srvsvc 3.0
        b.putInt(3);
        uuid(b, 0x8a885d04, 0x1ceb, 0x11c9, 0x9fe808002b104860L); // NDR 2.0
        b.putInt(2);
        return b.array();
    }

    static byte[] request(String server) {
        byte[] name = ("\\\\" + server + "\0").getBytes(StandardCharsets.UTF_16LE);
        int padded = (name.length + 3) & ~3;
        int stub = 16 + padded + 32;
        ByteBuffer b = header(REQUEST, 24 + stub, 2);
        b.putInt(stub).putShort((short) 0).putShort((short) OP_SHARE_ENUM);
        int chars = name.length / 2;
        b.putInt(0x00020000).putInt(chars).putInt(0).putInt(chars).put(name);
        b.position(b.position() + padded - name.length);
        b.putInt(1).putInt(1); // Level 1, twice: the value and the union's tag.
        b.putInt(0x00020004).putInt(0).putInt(0); // An empty container to be filled.
        b.putInt(-1); // No preferred maximum length.
        b.putInt(0x00020008).putInt(0); // Resume handle.
        return b.array();
    }

    static List<Share> parse(byte[] stub) throws IOException {
        ByteBuffer b = ByteBuffer.wrap(stub).order(ByteOrder.LITTLE_ENDIAN);
        try {
            b.getInt(); // Level.
            b.getInt(); // Union tag.
            List<Share> out = new ArrayList<>();
            if (b.getInt() != 0) { // Container.
                int count = b.getInt();
                if (b.getInt() != 0) { // Array.
                    b.getInt(); // Its size.
                    if (count < 0 || count > stub.length / 12) throw new IOException("Unreadable reply");
                    int[][] heads = new int[count][];
                    for (int i = 0; i < count; i++) {
                        heads[i] = new int[] {b.getInt(), b.getInt(), b.getInt()};
                    }
                    for (int[] h : heads) {
                        String name = h[0] == 0 ? "" : string(b);
                        String remark = h[2] == 0 ? "" : string(b);
                        out.add(new Share(name, h[1], remark));
                    }
                }
            }
            b.getInt(); // Total entries.
            if (b.getInt() != 0) b.getInt(); // Resume handle.
            int error = b.getInt();
            if (error == 5) throw new IOException("This account isn't allowed to list shares");
            if (error != 0) throw new IOException("The computer reported error " + error);
            return out;
        } catch (java.nio.BufferUnderflowException | IllegalArgumentException e) {
            throw new IOException("Unreadable reply", e);
        }
    }

    private static String string(ByteBuffer b) throws IOException {
        b.getInt(); // Maximum count.
        b.getInt(); // Offset.
        int chars = b.getInt();
        if (chars < 0 || chars > b.remaining() / 2) throw new IOException("Unreadable reply");
        byte[] text = new byte[chars * 2];
        b.get(text);
        int pad = (4 - text.length % 4) % 4;
        b.position(b.position() + Math.min(pad, b.remaining()));
        String s = new String(text, StandardCharsets.UTF_16LE);
        int end = s.indexOf('\0');
        return end < 0 ? s : s.substring(0, end);
    }
}
