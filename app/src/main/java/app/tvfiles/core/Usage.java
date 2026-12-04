package app.tvfiles.core;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What takes up the room in a folder: totals for it and for every folder inside it, and how the
 * bytes divide between kinds of file. Links are counted as items but never followed.
 */
public final class Usage {
    /** The kinds of file, in the order of Folder.types. */
    public static final String[] TYPES = {
            "Video", "Pictures", "Music", "Apps (APK)", "Archives", "Games and disc images", "Documents", "Other"};

    public static final class Folder {
        public long bytes;
        /** Files and folders at every depth below this one. */
        public long files, folders;
        /** Folders here or below that couldn't be read, so the totals are short. */
        public long unreadable;
        public final long[] types = new long[TYPES.length];
        public final Map<String, Folder> children = new LinkedHashMap<>();

        public long items() { return files + folders; }

        /** The folder at a path relative to this one, or null if it wasn't there. */
        public Folder find(String relative) {
            Folder at = this;
            for (String part : relative.split("/")) {
                if (part.isEmpty()) continue;
                at = at.children.get(part);
                if (at == null) return null;
            }
            return at;
        }
    }

    private Usage() {}

    /** Measures a folder. Progress counts the items looked at. */
    public static Folder scan(Fs fs, String path, Progress progress) throws Progress.Cancelled {
        Folder out = new Folder();
        scan(fs, path, out, progress);
        return out;
    }

    private static void scan(Fs fs, String path, Folder into, Progress progress) throws Progress.Cancelled {
        progress.check();
        List<Entry> entries;
        try {
            entries = fs.list(path);
        } catch (IOException | RuntimeException | LinkageError e) {
            // Android keeps some folders to itself.
            into.unreadable++;
            return;
        }
        for (Entry e : entries) {
            progress.add(1);
            if (e.dir) {
                into.folders++;
                Folder child = new Folder();
                into.children.put(e.name, child);
                if (e.link) continue;
                scan(fs, PathUtil.join(path, e.name), child, progress);
                into.bytes += child.bytes;
                into.files += child.files;
                into.folders += child.folders;
                into.unreadable += child.unreadable;
                for (int i = 0; i < TYPES.length; i++) into.types[i] += child.types[i];
            } else {
                into.files++;
                if (e.link) continue;
                into.bytes += e.size;
                into.types[type(e.name)] += e.size;
            }
        }
    }

    /** The index in TYPES for a file name. */
    public static int type(String name) {
        switch (PathUtil.extension(name)) {
            case "mp4": case "mkv": case "avi": case "mov": case "webm": case "ts": case "m4v":
            case "mpg": case "mpeg": case "wmv": case "m2ts":
                return 0;
            case "jpg": case "jpeg": case "png": case "gif": case "webp": case "bmp":
            case "heic": case "heif": case "avif":
                return 1;
            case "mp3": case "flac": case "m4a": case "ogg": case "wav": case "aac": case "opus":
                return 2;
            case "apk": case "apkm": case "apks": case "xapk": case "obb":
                return 3;
            case "zip": case "7z": case "rar": case "tar": case "gz": case "001":
                return 4;
            case "nes": case "sfc": case "smc": case "gb": case "gbc": case "gba": case "n64": case "z64":
            case "v64": case "nds": case "3ds": case "sms": case "gg": case "gen": case "md": case "a26":
            case "pce": case "iso": case "chd": case "cue": case "bin": case "img": case "pbp": case "cso":
            case "rvz": case "wbfs": case "gcm":
                return 5;
            case "txt": case "pdf": case "doc": case "docx": case "xls": case "xlsx": case "nfo": case "srt":
                return 6;
            default:
                return 7;
        }
    }

    /** One thing in a folder, with the room it takes. */
    public static final class Part {
        public static final String FILE = "file", FOLDER = "folder", TRASH = "trash",
                SYSTEM = "system", FREE = "free";

        public final String name;
        public final String kind;
        public final long bytes;
        /** What is inside a folder; zero for anything else. */
        public final long items;

        public Part(String name, String kind, long bytes, long items) {
            this.name = name;
            this.kind = kind;
            this.bytes = bytes;
            this.items = items;
        }
    }

    /**
     * What a measured folder is made of, largest first. For a whole drive, give its size and free
     * space: what the files don't explain (apps, the system, protected folders) and the free
     * space are then added at the end. Otherwise pass -1.
     */
    public static List<Part> parts(Folder measured, List<Entry> listing, long total, long free) {
        List<Part> out = new ArrayList<>();
        for (Entry e : listing) {
            if (e.dir) {
                Folder f = measured.children.get(e.name);
                boolean trash = e.name.equals(Trash.DIR);
                out.add(new Part(trash ? "Trash" : e.name, trash ? Part.TRASH : Part.FOLDER,
                        f == null ? 0 : f.bytes, f == null ? 0 : f.items()));
            } else if (!e.link) {
                out.add(new Part(e.name, Part.FILE, e.size, 0));
            }
        }
        out.sort((a, b) -> a.bytes != b.bytes ? Long.compare(b.bytes, a.bytes)
                : Sorter.natural(a.name, b.name));
        if (total > 0 && free >= 0) {
            long rest = total - free - measured.bytes;
            if (rest > 0) out.add(new Part("Apps, system and protected files", Part.SYSTEM, rest, 0));
            out.add(new Part("Free space", Part.FREE, free, 0));
        }
        return out;
    }
}
