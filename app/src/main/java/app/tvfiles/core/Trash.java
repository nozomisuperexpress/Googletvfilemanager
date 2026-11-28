package app.tvfiles.core;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** A per-volume trash folder. Moving there is a rename, so it is instant. */
public final class Trash {
    public static final String DIR = ".TVFilesTrash";
    private static final String INFO = "info";
    private static final String DATA = "data";

    public static final class Item {
        public final File holder;
        public final File file;
        public final String originalPath;
        public final long deletedAt;

        Item(File holder, File file, String originalPath, long deletedAt) {
            this.holder = holder;
            this.file = file;
            this.originalPath = originalPath;
            this.deletedAt = deletedAt;
        }
    }

    private Trash() {}

    /** Returns what was put in the trash. */
    public static Item move(String path, String volumeRoot) throws IOException {
        File source = new File(path).getAbsoluteFile();
        File trash = new File(volumeRoot, DIR);
        String s = source.getPath() + "/";
        String t = trash.getPath() + "/";
        if (t.startsWith(s) || s.startsWith(t) || !s.startsWith(new File(volumeRoot).getPath() + "/")) {
            throw new IOException("This item can't be moved to the trash");
        }
        File holder = new File(trash, System.currentTimeMillis() + "-" + UUID.randomUUID().toString().substring(0, 8));
        File data = new File(holder, DATA);
        if (!data.mkdirs()) throw new IOException("Can't create the trash folder");
        File info = new File(holder, INFO);
        long now = System.currentTimeMillis();
        Files.write(info.toPath(), (now + "\n" + source.getPath()).getBytes(StandardCharsets.UTF_8));
        if (!source.renameTo(new File(data, source.getName()))) {
            info.delete();
            data.delete();
            holder.delete();
            throw new IOException("Can't move " + source.getName() + " to the trash");
        }
        return new Item(holder, new File(data, source.getName()), source.getPath(), now);
    }

    /** After a file has been moved out of the trash by path, removes its bookkeeping. */
    public static void forgetMoved(String path) {
        File file = new File(path);
        File data = file.getParentFile();
        if (file.exists() || data == null || !data.getName().equals(DATA)) return;
        File holder = data.getParentFile();
        if (holder == null || holder.getParentFile() == null
                || !holder.getParentFile().getName().equals(DIR)) return;
        new File(holder, INFO).delete();
        data.delete();
        holder.delete();
    }

    /** True for an item as listed in the trash, as opposed to something inside a trashed folder. */
    public static boolean isTopItem(String path) {
        File data = new File(path).getParentFile();
        File holder = data == null ? null : data.getParentFile();
        File trash = holder == null ? null : holder.getParentFile();
        return trash != null && data.getName().equals(DATA) && trash.getName().equals(DIR);
    }

    public static List<Item> list(String volumeRoot) {
        List<Item> out = new ArrayList<>();
        File[] holders = new File(volumeRoot, DIR).listFiles();
        if (holders == null) return out;
        for (File holder : holders) {
            try {
                String info = new String(Files.readAllBytes(new File(holder, INFO).toPath()), StandardCharsets.UTF_8);
                int nl = info.indexOf('\n');
                File[] data = new File(holder, DATA).listFiles();
                if (nl < 0 || data == null || data.length != 1) continue;
                out.add(new Item(holder, data[0], info.substring(nl + 1), Long.parseLong(info.substring(0, nl))));
            } catch (IOException | NumberFormatException ignored) {
                // Not one of ours.
            }
        }
        out.sort((a, b) -> Long.compare(b.deletedAt, a.deletedAt));
        return out;
    }

    /** Puts an item back, adding a number if its old name has been reused. Returns the new path. */
    public static String restore(Item item) throws IOException {
        File original = new File(item.originalPath);
        File parent = original.getParentFile();
        if (parent == null || (!parent.isDirectory() && !parent.mkdirs())) {
            throw new IOException("Can't recreate the original folder");
        }
        String name = PathUtil.uniqueName(original.getName(), item.file.isDirectory(),
                n -> new File(parent, n).exists());
        File target = new File(parent, name);
        if (!item.file.renameTo(target)) throw new IOException("Can't restore " + original.getName());
        purge(item, new Progress());
        return target.getPath();
    }

    public static void purge(Item item, Progress progress) throws IOException {
        Tree.delete(new LocalFs(), item.holder.getPath(), progress);
    }
}
