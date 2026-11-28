package app.tvfiles.smb;

import app.tvfiles.core.Entry;
import app.tvfiles.core.Fs;
import app.tvfiles.core.PathUtil;
import com.hierynomus.msdtyp.AccessMask;
import com.hierynomus.msfscc.FileAttributes;
import com.hierynomus.msfscc.fileinformation.FileAllInformation;
import com.hierynomus.msfscc.fileinformation.FileIdBothDirectoryInformation;
import com.hierynomus.mssmb2.SMB2CreateDisposition;
import com.hierynomus.mssmb2.SMB2ShareAccess;
import com.hierynomus.smbj.SMBClient;
import com.hierynomus.smbj.SmbConfig;
import com.hierynomus.smbj.auth.AuthenticationContext;
import com.hierynomus.smbj.connection.Connection;
import com.hierynomus.smbj.session.Session;
import com.hierynomus.smbj.share.DiskEntry;
import com.hierynomus.smbj.share.DiskShare;
import com.hierynomus.smbj.share.File;
import java.io.FilterInputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/** A Windows (SMB 2/3) network share. */
public final class SmbFs implements Fs {
    private final String id;
    private final String host;
    private final String shareName;
    private final String user;
    private final String password;
    private final String domain;
    private SMBClient client;
    private DiskShare share;
    private Connection connection;

    public SmbFs(String id, String host, String shareName, String user, String password, String domain) {
        this.id = id;
        this.host = host;
        this.shareName = shareName;
        this.user = user;
        this.password = password;
        this.domain = domain;
    }

    @Override public String id() { return id; }

    /** Connects on first use and reconnects after a dropped connection. */
    private synchronized DiskShare share() throws IOException {
        if (share != null && connection.isConnected() && share.isConnected()) return share;
        close();
        try {
            if (client == null) {
                client = new SMBClient(SmbConfig.builder()
                        .withTimeout(30, TimeUnit.SECONDS)
                        .withSoTimeout(60, TimeUnit.SECONDS)
                        .withSecurityProvider(new com.hierynomus.security.bc.BCSecurityProvider())
                        .build());
            }
            int port = 445;
            String name = host;
            int colon = host.lastIndexOf(':');
            if (colon > 0 && host.indexOf(':') == colon) {
                name = host.substring(0, colon);
                port = Integer.parseInt(host.substring(colon + 1));
            }
            connection = client.connect(name, port);
            AuthenticationContext auth = user.isEmpty() ? AuthenticationContext.guest()
                    : new AuthenticationContext(user, password.toCharArray(), domain);
            Session session = connection.authenticate(auth);
            share = (DiskShare) session.connectShare(shareName);
            return share;
        } catch (IOException | RuntimeException e) {
            close();
            throw wrap(e);
        }
    }

    public synchronized void close() {
        share = null;
        if (connection != null) {
            try {
                connection.close(true);
            } catch (IOException | RuntimeException ignored) {
                // Already broken.
            }
            connection = null;
        }
    }

    private static IOException wrap(Exception e) {
        return e instanceof IOException ? (IOException) e : new IOException("Network share: " + e.getMessage(), e);
    }

    private static String win(String path) {
        String p = path.startsWith("/") ? path.substring(1) : path;
        return p.replace('/', '\\');
    }

    @Override public List<Entry> list(String path) throws IOException {
        try {
            List<Entry> out = new ArrayList<>();
            for (FileIdBothDirectoryInformation f : share().list(win(path))) {
                String name = f.getFileName();
                if (name.equals(".") || name.equals("..")) continue;
                long attributes = f.getFileAttributes();
                boolean dir = (attributes & FileAttributes.FILE_ATTRIBUTE_DIRECTORY.getValue()) != 0;
                boolean link = (attributes & FileAttributes.FILE_ATTRIBUTE_REPARSE_POINT.getValue()) != 0;
                out.add(new Entry(name, dir, dir ? 0 : f.getEndOfFile(),
                        f.getLastWriteTime().toEpochMillis(), link));
            }
            return out;
        } catch (RuntimeException e) {
            throw wrap(e);
        }
    }

    @Override public Entry stat(String path) throws IOException {
        try {
            DiskShare s = share();
            String p = win(path);
            if (p.isEmpty()) return new Entry("", true, 0, 0);
            boolean dir = s.folderExists(p);
            if (!dir && !s.fileExists(p)) return null;
            FileAllInformation info = s.getFileInformation(p);
            long attributes = info.getBasicInformation().getFileAttributes();
            boolean link = (attributes & FileAttributes.FILE_ATTRIBUTE_REPARSE_POINT.getValue()) != 0;
            return new Entry(PathUtil.name(path), dir,
                    dir ? 0 : info.getStandardInformation().getEndOfFile(),
                    info.getBasicInformation().getLastWriteTime().toEpochMillis(), link);
        } catch (RuntimeException e) {
            throw wrap(e);
        }
    }

    private File open(String path, AccessMask access, SMB2CreateDisposition disposition) throws IOException {
        try {
            return share().openFile(win(path), EnumSet.of(access), null, SMB2ShareAccess.ALL, disposition, null);
        } catch (RuntimeException e) {
            throw wrap(e);
        }
    }

    @Override public InputStream openRead(String path) throws IOException {
        final File file = open(path, AccessMask.GENERIC_READ, SMB2CreateDisposition.FILE_OPEN);
        return new FilterInputStream(file.getInputStream()) {
            @Override public int read(byte[] b, int off, int len) throws IOException {
                try {
                    return super.read(b, off, len);
                } catch (RuntimeException e) {
                    throw wrap(e);
                }
            }
            @Override public void close() throws IOException {
                try {
                    super.close();
                    file.close();
                } catch (RuntimeException e) {
                    throw wrap(e);
                }
            }
        };
    }

    @Override public OutputStream openWrite(String path) throws IOException {
        final File file = open(path, AccessMask.GENERIC_WRITE, SMB2CreateDisposition.FILE_OVERWRITE_IF);
        final OutputStream out = file.getOutputStream();
        return new FilterOutputStream(out) {
            private boolean closed;
            @Override public void write(byte[] b, int off, int len) throws IOException {
                try {
                    out.write(b, off, len);
                } catch (RuntimeException e) {
                    throw wrap(e);
                }
            }
            @Override public void close() throws IOException {
                if (closed) return;
                closed = true;
                try {
                    try {
                        out.close();
                    } finally {
                        file.close();
                    }
                } catch (RuntimeException e) {
                    throw wrap(e);
                }
            }
        };
    }

    @Override public RandomSource openRandom(String path) throws IOException {
        final File file = open(path, AccessMask.GENERIC_READ, SMB2CreateDisposition.FILE_OPEN);
        final long length;
        try {
            length = file.getFileInformation().getStandardInformation().getEndOfFile();
        } catch (RuntimeException e) {
            file.close();
            throw wrap(e);
        }
        return new RandomSource() {
            @Override public long length() { return length; }
            @Override public int read(long position, byte[] b, int off, int len) throws IOException {
                if (position >= length) return -1;
                try {
                    return file.read(b, position, off, len);
                } catch (RuntimeException e) {
                    throw wrap(e);
                }
            }
            @Override public void close() throws IOException {
                try {
                    file.close();
                } catch (RuntimeException e) {
                    throw wrap(e);
                }
            }
        };
    }

    @Override public void mkdir(String path) throws IOException {
        try {
            DiskShare s = share();
            if (!s.folderExists(win(path))) s.mkdir(win(path));
        } catch (RuntimeException e) {
            throw wrap(e);
        }
    }

    @Override public void delete(String path) throws IOException {
        Entry e = stat(path);
        if (e == null) throw new IOException("No longer exists: " + PathUtil.name(path));
        try {
            if (e.dir) share().rmdir(win(path), false);
            else share().rm(win(path));
        } catch (RuntimeException x) {
            throw wrap(x);
        }
    }

    @Override public void rename(String from, String to) throws IOException {
        try (DiskEntry entry = share().open(win(from),
                EnumSet.of(AccessMask.DELETE, AccessMask.GENERIC_READ), null, SMB2ShareAccess.ALL,
                SMB2CreateDisposition.FILE_OPEN, null)) {
            entry.rename(win(to), false);
        } catch (RuntimeException e) {
            throw wrap(e);
        }
    }

    @Override public void setModified(String path, long time) {
        // The server's own timestamp is kept.
    }

    @Override public String identity(String path) {
        String p = path.endsWith("/") && path.length() > 1 ? path.substring(0, path.length() - 1) : path;
        return ("smb://" + host + "/" + shareName + p).toLowerCase(Locale.ROOT);
    }

    @Override public long freeSpace(String path) {
        try {
            return share().getShareInformation().getCallerFreeSpace();
        } catch (IOException | RuntimeException e) {
            return -1;
        }
    }
}
