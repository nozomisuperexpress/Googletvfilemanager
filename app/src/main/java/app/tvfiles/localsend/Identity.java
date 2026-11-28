package app.tvfiles.localsend;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.PKCS8EncodedKeySpec;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;

/** This device's TLS key and self-signed certificate. LocalSend identifies devices by its hash. */
public final class Identity {
    public final byte[] privateKey;
    public final byte[] certificate;
    public final String fingerprint;
    private final PrivateKey key;
    private final X509Certificate parsed;

    private Identity(byte[] privateKey, byte[] certificate) throws GeneralSecurityException {
        this.privateKey = privateKey;
        this.certificate = certificate;
        this.fingerprint = hash(certificate);
        this.key = KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(privateKey));
        this.parsed = (X509Certificate) CertificateFactory.getInstance("X.509")
                .generateCertificate(new ByteArrayInputStream(certificate));
    }

    public static Identity load(byte[] privateKey, byte[] certificate) throws GeneralSecurityException {
        return new Identity(privateKey, certificate);
    }

    public static Identity create() throws GeneralSecurityException {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair pair = generator.generateKeyPair();

        // SHA-256 with RSA, and the common name used for both issuer and subject.
        byte[] algorithm = der(0x30,
                new byte[] {0x06, 0x09, 0x2A, (byte) 0x86, 0x48, (byte) 0x86, (byte) 0xF7, 0x0D, 0x01, 0x01, 0x0B},
                new byte[] {0x05, 0x00});
        byte[] name = der(0x30, der(0x31, der(0x30,
                new byte[] {0x06, 0x03, 0x55, 0x04, 0x03},
                der(0x0C, "TV Files".getBytes(StandardCharsets.UTF_8)))));
        byte[] serial = new BigInteger(63, new SecureRandom()).add(BigInteger.ONE).toByteArray();
        byte[] validity = der(0x30,
                der(0x17, "250101000000Z".getBytes(StandardCharsets.US_ASCII)),
                der(0x17, "491231235959Z".getBytes(StandardCharsets.US_ASCII)));
        byte[] body = der(0x30,
                der(0xA0, der(0x02, new byte[] {2})),
                der(0x02, serial), algorithm, name, validity, name,
                pair.getPublic().getEncoded());

        Signature signer = Signature.getInstance("SHA256withRSA");
        signer.initSign(pair.getPrivate());
        signer.update(body);
        byte[] certificate = der(0x30, body, algorithm, der(0x03, new byte[] {0}, signer.sign()));
        return new Identity(pair.getPrivate().getEncoded(), certificate);
    }

    private static byte[] der(int tag, byte[]... parts) {
        ByteArrayOutputStream content = new ByteArrayOutputStream();
        for (byte[] p : parts) content.write(p, 0, p.length);
        int n = content.size();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(tag);
        if (n < 128) {
            out.write(n);
        } else if (n < 256) {
            out.write(0x81);
            out.write(n);
        } else {
            out.write(0x82);
            out.write(n >> 8);
            out.write(n & 0xFF);
        }
        byte[] c = content.toByteArray();
        out.write(c, 0, c.length);
        return out.toByteArray();
    }

    public static String hash(byte[] data) {
        try {
            return hex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    public static String hex(byte[] data) {
        StringBuilder b = new StringBuilder(data.length * 2);
        for (byte x : data) b.append(String.format("%02X", x & 0xFF));
        return b.toString();
    }

    /** An SSL context that presents this certificate and uses the given trust rules. */
    public SSLContext context(TrustManager trust) throws GeneralSecurityException, IOException {
        char[] password = "local".toCharArray();
        KeyStore store = KeyStore.getInstance("PKCS12");
        store.load(null, null);
        store.setKeyEntry("tvfiles", key, password, new Certificate[] {parsed});
        KeyManagerFactory keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keys.init(store, password);
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(keys.getKeyManagers(), trust == null ? null : new TrustManager[] {trust}, null);
        return context;
    }
}
