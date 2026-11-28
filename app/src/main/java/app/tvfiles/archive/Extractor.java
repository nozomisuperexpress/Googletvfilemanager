package app.tvfiles.archive;

import app.tvfiles.core.Conflicts;
import app.tvfiles.core.Entry;
import app.tvfiles.core.FileSink;
import app.tvfiles.core.Fs;
import app.tvfiles.core.PathUtil;
import app.tvfiles.core.Progress;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import net.sf.sevenzipjbinding.ArchiveFormat;
import net.sf.sevenzipjbinding.ExtractAskMode;
import net.sf.sevenzipjbinding.ExtractOperationResult;
import net.sf.sevenzipjbinding.IArchiveExtractCallback;
import net.sf.sevenzipjbinding.IArchiveOpenCallback;
import net.sf.sevenzipjbinding.IArchiveOpenVolumeCallback;
import net.sf.sevenzipjbinding.ICryptoGetTextPassword;
import net.sf.sevenzipjbinding.IInArchive;
import net.sf.sevenzipjbinding.IInStream;
import net.sf.sevenzipjbinding.ISequentialOutStream;
import net.sf.sevenzipjbinding.PropID;
import net.sf.sevenzipjbinding.SevenZip;
import net.sf.sevenzipjbinding.SevenZipException;

/** Extracts ZIP and 7z archives (including split .7z.001 sets) with the native 7-Zip engine. */
public final class Extractor {

    /** Asks the user for a password. Returns null to give up. */
    public interface Passwords {
        String ask(String archive, boolean wrong);
    }

    public static final class Result {
        public int files;
        public int skipped;
        public final List<String> errors = new ArrayList<>();
    }

    private final Fs from;
    private final String path;
    private final Fs to;
    private final String destDir;
    private final Conflicts conflicts;
    private final Progress progress;
    private final Result result = new Result();
    private Conflicts.Choice remembered;
    private String password;

    public Extractor(Fs from, String path, Fs to, String destDir, Conflicts conflicts, Progress progress) {
        this.from = from;
        this.path = path;
        this.to = to;
        this.destDir = destDir;
        this.conflicts = conflicts;
        this.progress = progress;
    }

    /** Reads the archive through our storage layer, so it also works on network shares. */
    private static final class Stream implements IInStream {
        private final Fs.RandomSource source;
        private long position;

        Stream(Fs.RandomSource source) { this.source = source; }

        @Override public int read(byte[] data) throws SevenZipException {
            try {
                int n = source.read(position, data, 0, data.length);
                if (n <= 0) return 0;
                position += n;
                return n;
            } catch (IOException e) {
                throw new SevenZipException("Read failed: " + e.getMessage(), e);
            }
        }

        @Override public long seek(long offset, int origin) throws SevenZipException {
            try {
                if (origin == SEEK_SET) position = offset;
                else if (origin == SEEK_CUR) position += offset;
                else position = source.length() + offset;
                return position;
            } catch (IOException e) {
                throw new SevenZipException("Seek failed: " + e.getMessage(), e);
            }
        }

        public void close() throws IOException { source.close(); }
    }

    /** Supplies the password and, for split archives, the following parts. */
    private final class Opener implements IArchiveOpenCallback, ICryptoGetTextPassword,
            IArchiveOpenVolumeCallback {
        final List<Stream> streams = new ArrayList<>();
        boolean passwordWanted;

        @Override public void setTotal(Long files, Long bytes) { }
        @Override public void setCompleted(Long files, Long bytes) { }

        @Override public String cryptoGetTextPassword() {
            passwordWanted = true;
            return password == null ? "" : password;
        }

        @Override public Object getProperty(PropID id) {
            return id == PropID.NAME ? PathUtil.name(path) : null;
        }

        @Override public IInStream getStream(String name) throws SevenZipException {
            try {
                if (!PathUtil.validName(name)) return null;
                String part = PathUtil.join(PathUtil.parent(path), name);
                if (from.stat(part) == null) return null;
                Stream s = new Stream(from.openRandom(part));
                streams.add(s);
                return s;
            } catch (IOException e) {
                throw new SevenZipException("Can't open " + name, e);
            }
        }

        void close() {
            for (Stream s : streams) {
                try { s.close(); } catch (IOException ignored) { }
            }
        }
    }

    public Result run(Passwords passwords) throws IOException {
        String name = PathUtil.name(path);
        boolean wrong = false;
        while (true) {
            progress.check();
            Opener opener = new Opener();
            IInArchive archive = null;
            try {
                IInStream first = opener.getStream(name);
                if (first == null) throw new IOException("The archive no longer exists");
                String lower = name.toLowerCase(Locale.ROOT);
                if (lower.endsWith(".7z.001")) {
                    archive = SevenZip.openInArchive(ArchiveFormat.SEVEN_ZIP,
                            new net.sf.sevenzipjbinding.impl.VolumedArchiveInStream(name, opener), opener);
                } else {
                    archive = SevenZip.openInArchive(
                            lower.endsWith(".7z") ? ArchiveFormat.SEVEN_ZIP : ArchiveFormat.ZIP, first, opener);
                }
                int probe = scan(archive);
                if (probe >= 0 && !passwordWorks(archive, probe)) {
                    wrong = password != null;
                } else {
                    extract(archive);
                    progress.check();
                    return result;
                }
            } catch (SevenZipException e) {
                progress.check();
                if (!opener.passwordWanted) {
                    throw new IOException("Can't extract this archive: " + e.getMessage(), e);
                }
                wrong = password != null;
            } finally {
                if (archive != null) {
                    try { archive.close(); } catch (SevenZipException ignored) { }
                }
                opener.close();
            }
            password = passwords.ask(name, wrong);
            if (password == null) throw new Progress.Cancelled();
        }
    }

    /** Totals the sizes and returns the smallest encrypted file, or -1 if none is encrypted. */
    private int scan(IInArchive archive) throws SevenZipException {
        long total = 0;
        int probe = -1;
        long probeSize = Long.MAX_VALUE;
        int count = archive.getNumberOfItems();
        for (int i = 0; i < count; i++) {
            if (Boolean.TRUE.equals(archive.getProperty(i, PropID.IS_FOLDER))) continue;
            Object size = archive.getProperty(i, PropID.SIZE);
            long bytes = size instanceof Long ? (Long) size : 0;
            total += bytes;
            if (Boolean.TRUE.equals(archive.getProperty(i, PropID.ENCRYPTED)) && bytes < probeSize) {
                probe = i;
                probeSize = bytes;
            }
        }
        progress.setDone(0);
        progress.setTotal(total);
        return probe;
    }

    private final class Tester implements IArchiveExtractCallback, ICryptoGetTextPassword {
        boolean ok;
        @Override public ISequentialOutStream getStream(int index, ExtractAskMode mode) { return null; }
        @Override public void prepareOperation(ExtractAskMode mode) { }
        @Override public void setOperationResult(ExtractOperationResult r) { ok = r == ExtractOperationResult.OK; }
        @Override public void setTotal(long total) { }
        @Override public void setCompleted(long done) throws SevenZipException { stopIfCancelled(); }
        @Override public String cryptoGetTextPassword() { return password == null ? "" : password; }
    }

    private boolean passwordWorks(IInArchive archive, int index) throws SevenZipException {
        if (password == null) return false;
        Tester tester = new Tester();
        archive.extract(new int[] {index}, true, tester);
        return tester.ok;
    }

    private void stopIfCancelled() throws SevenZipException {
        if (progress.isCancelled()) throw new SevenZipException("Cancelled");
    }

    private void extract(IInArchive archive) throws IOException {
        Writer writer = new Writer(archive);
        try {
            archive.extract(null, false, writer);
        } catch (SevenZipException e) {
            progress.check();
            if (writer.failure != null) throw new IOException(writer.failure, e);
            throw new IOException("Extraction stopped: " + e.getMessage(), e);
        } finally {
            writer.abort();
        }
    }

    private final class Writer implements IArchiveExtractCallback, ICryptoGetTextPassword {
        private final IInArchive archive;
        private FileSink sink;
        private String finalName;
        private boolean replace;
        private long modified;
        String failure;

        Writer(IInArchive archive) { this.archive = archive; }

        @Override public ISequentialOutStream getStream(int index, ExtractAskMode mode) throws SevenZipException {
            abort();
            stopIfCancelled();
            if (mode != ExtractAskMode.EXTRACT) return null;
            String raw = (String) archive.getProperty(index, PropID.PATH);
            if (raw == null || raw.isEmpty()) raw = PathUtil.baseName(PathUtil.name(path));
            List<String> parts = PathUtil.safeSegments(raw);
            if (parts == null) {
                result.errors.add("Skipped unsafe path: " + raw);
                return null;
            }
            boolean folder = Boolean.TRUE.equals(archive.getProperty(index, PropID.IS_FOLDER));
            try {
                String dir = destDir;
                for (int i = 0; i < parts.size() - (folder ? 0 : 1); i++) {
                    dir = PathUtil.join(dir, parts.get(i));
                    to.mkdir(dir);
                }
                if (folder) return null;
                finalName = parts.get(parts.size() - 1);
                progress.setCurrent(finalName);
                Object time = archive.getProperty(index, PropID.LAST_MODIFICATION_TIME);
                modified = time instanceof Date ? ((Date) time).getTime() : 0;
                replace = false;
                if (!chooseName(dir, archive.getProperty(index, PropID.SIZE))) {
                    result.skipped++;
                    return null;
                }
                sink = new FileSink(to, dir);
            } catch (IOException | RuntimeException e) {
                result.errors.add(raw + ": " + e.getMessage());
                return null;
            }
            final FileSink current = sink;
            return data -> {
                stopIfCancelled();
                try {
                    current.write(data, 0, data.length);
                } catch (IOException e) {
                    failure = "Can't write: " + e.getMessage();
                    throw new SevenZipException(failure, e);
                }
                progress.add(data.length);
                return data.length;
            };
        }

        /** Applies the conflict choice; false means skip this file. */
        private boolean chooseName(String dir, Object size) throws IOException {
            Entry existing = to.stat(PathUtil.join(dir, finalName));
            if (existing == null) return true;
            boolean canReplace = !existing.dir;
            Conflicts.Choice choice = remembered;
            if (choice == null || (choice == Conflicts.Choice.REPLACE && !canReplace)) {
                Entry incoming = new Entry(finalName, false, size instanceof Long ? (Long) size : 0, modified);
                Conflicts.Decision d = conflicts.ask(finalName, existing, incoming, canReplace);
                choice = d.choice;
                if (d.applyToAll) remembered = choice;
            }
            switch (choice) {
                case CANCEL:
                    progress.cancel();
                    throw new Progress.Cancelled();
                case SKIP:
                    return false;
                case KEEP_BOTH:
                    finalName = PathUtil.uniqueName(finalName, false, n -> {
                        try {
                            return to.stat(PathUtil.join(dir, n)) != null;
                        } catch (IOException e) {
                            throw new IllegalStateException(e.getMessage(), e);
                        }
                    });
                    return true;
                default:
                    replace = canReplace;
                    return canReplace;
            }
        }

        @Override public void setOperationResult(ExtractOperationResult r) throws SevenZipException {
            if (sink == null) {
                stopIfCancelled();
                return;
            }
            FileSink done = sink;
            sink = null;
            if (r != ExtractOperationResult.OK) {
                done.abort();
                result.errors.add(finalName + ": damaged, unsupported or wrong password (" + r + ")");
                return;
            }
            try {
                done.commit(finalName, replace, modified);
                result.files++;
            } catch (IOException e) {
                result.errors.add(finalName + ": " + e.getMessage());
            }
        }

        void abort() {
            if (sink != null) sink.abort();
            sink = null;
        }

        @Override public void prepareOperation(ExtractAskMode mode) { }
        @Override public void setTotal(long total) { }
        @Override public void setCompleted(long done) throws SevenZipException { stopIfCancelled(); }
        @Override public String cryptoGetTextPassword() { return password == null ? "" : password; }
    }
}
