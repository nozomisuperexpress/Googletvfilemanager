package app.tvfiles.core;

import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.zip.CRC32;

/** The fingerprints used to check that a file, such as a console BIOS or ROM, is the right one. */
public final class Checksums {
    private Checksums() {}

    /** Reads a file once and returns CRC32, MD5, SHA-1 and SHA-256, in that order, as hex. */
    public static Map<String, String> of(InputStream in, Progress progress) throws IOException {
        CRC32 crc = new CRC32();
        String[] names = {"MD5", "SHA-1", "SHA-256"};
        MessageDigest[] digests = new MessageDigest[names.length];
        try {
            for (int i = 0; i < names.length; i++) digests[i] = MessageDigest.getInstance(names[i]);
        } catch (NoSuchAlgorithmException e) {
            throw new IOException(e.getMessage(), e);
        }
        byte[] buffer = new byte[128 * 1024];
        int n;
        while ((n = in.read(buffer)) != -1) {
            progress.check();
            crc.update(buffer, 0, n);
            for (MessageDigest d : digests) d.update(buffer, 0, n);
            progress.add(n);
        }
        Map<String, String> out = new LinkedHashMap<>();
        out.put("CRC32", String.format(Locale.US, "%08x", crc.getValue()));
        for (int i = 0; i < names.length; i++) out.put(names[i], hex(digests[i].digest()));
        return out;
    }

    private static String hex(byte[] bytes) {
        StringBuilder b = new StringBuilder(bytes.length * 2);
        for (byte x : bytes) b.append(Character.forDigit((x >> 4) & 15, 16)).append(Character.forDigit(x & 15, 16));
        return b.toString();
    }
}
