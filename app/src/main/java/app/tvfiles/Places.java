package app.tvfiles;

import android.content.Context;
import android.os.Environment;
import android.os.storage.StorageManager;
import android.os.storage.StorageVolume;
import app.tvfiles.core.Fs;
import app.tvfiles.core.Loc;
import app.tvfiles.core.LocalFs;
import app.tvfiles.core.PathUtil;
import app.tvfiles.core.Progress;
import app.tvfiles.core.Trash;
import app.tvfiles.core.Virtual;
import app.tvfiles.net.NetBios;
import app.tvfiles.net.Scanner;
import app.tvfiles.smb.SmbFs;
import android.util.Log;
import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

/** Every storage the app can browse: device volumes and saved network shares. */
public final class Places {
    public static final class Volume {
        public final String name;
        public final String path;
        Volume(String name, String path) {
            this.name = name;
            this.path = path;
        }
    }

    private final Context context;
    private final Settings settings;
    private final LocalFs local = new LocalFs();
    private final Map<String, SmbFs> smb = new HashMap<>();

    Places(Context context, Settings settings) {
        this.context = context;
        this.settings = settings;
    }

    public List<Volume> volumes() {
        List<Volume> out = new ArrayList<>();
        StorageManager manager = context.getSystemService(StorageManager.class);
        for (StorageVolume v : manager.getStorageVolumes()) {
            File dir = v.getDirectory();
            if (dir != null) out.add(new Volume(v.getDescription(context), dir.getPath()));
        }
        return out;
    }

    public Loc home() {
        return new Loc(LocalFs.ID, Environment.getExternalStorageDirectory().getPath());
    }

    /** The volume containing a local path, or null. */
    public Volume volumeOf(String path) {
        for (Volume v : volumes()) {
            if (path.equals(v.path) || path.startsWith(v.path + "/")) return v;
        }
        return null;
    }

    /** Returns null if a network share has since been removed. */
    public synchronized Fs fs(String id) {
        if (LocalFs.ID.equals(id)) return local;
        SmbFs existing = smb.get(id);
        if (existing != null) return existing;
        for (Settings.Share s : settings.shares()) {
            if (s.id.equals(id)) {
                SmbFs fs = new SmbFs(s.id, s.host, s.share, s.user, s.password, s.domain,
                        () -> relocate(s.id));
                smb.put(id, fs);
                return fs;
            }
        }
        return null;
    }

    /** Drops a cached connection after its settings change. */
    public synchronized void forget(String id) {
        SmbFs old = smb.remove(id);
        if (old != null) new Thread(old::close).start();
    }

    /** Closes every network connection; they reopen when next used. */
    public synchronized void forgetAll() {
        for (String id : new ArrayList<>(smb.keySet())) forget(id);
    }

    /** Searches the network for a computer whose address has changed. Blocks. */
    private String relocate(String id) {
        Settings.Share s = share(id);
        if (s == null || s.computer.isEmpty()) return null;
        int port = SmbFs.port(s.host);
        AtomicReference<String> found = new AtomicReference<>();
        Progress progress = new Progress();
        Scanner.scan(Scanner.targets(), port, progress, (ip, name) -> {
            if (NetBios.same(name, s.computer)) {
                found.set(ip);
                progress.cancel();
            }
        });
        if (found.get() == null) return null;
        String address = port == Scanner.SMB_PORT ? found.get() : found.get() + ":" + port;
        List<Settings.Share> all = settings.shares();
        for (Settings.Share x : all) if (x.id.equals(id)) x.host = address;
        try {
            settings.setShares(all);
        } catch (Exception e) {
            Log.w("TVFiles", "Saving the new address", e);
        }
        return address;
    }

    private Settings.Share share(String id) {
        for (Settings.Share s : settings.shares()) if (s.id.equals(id)) return s;
        return null;
    }

    /** Short name for a tab. */
    public String title(Loc loc) {
        if (Virtual.isTrash(loc)) return "Trash";
        if (Virtual.isSearch(loc)) return "Search: " + Virtual.query(loc);
        if (!loc.path.equals("/")) {
            Volume v = LocalFs.ID.equals(loc.fs) ? volumeOf(loc.path) : null;
            return v != null && v.path.equals(loc.path) ? v.name : PathUtil.name(loc.path);
        }
        Settings.Share s = share(loc.fs);
        return s == null ? "/" : s.label();
    }

    /** Readable full location. */
    public String describe(Loc loc) {
        StringBuilder b = new StringBuilder();
        for (Crumb c : crumbs(loc)) {
            if (b.length() > 0) b.append(" / ");
            b.append(c.label);
        }
        return b.toString();
    }

    public static final class Crumb {
        public final String label;
        public final Loc loc;
        Crumb(String label, Loc loc) {
            this.label = label;
            this.loc = loc;
        }
    }

    /** The clickable path to a location, outermost first. */
    public List<Crumb> crumbs(Loc loc) {
        List<Crumb> out = new ArrayList<>();
        if (Virtual.isSearch(loc)) {
            out.addAll(crumbs(Virtual.base(loc)));
            out.add(new Crumb("Search: " + Virtual.query(loc), loc));
            return out;
        }
        for (Loc at = loc; ; at = parent(at)) {
            out.add(0, new Crumb(title(at), at));
            if (isRoot(at)) return out;
        }
    }

    /** The folder one level up. */
    public Loc parent(Loc loc) {
        if (Virtual.isSearch(loc)) return Virtual.base(loc);
        if (Trash.isTopItem(loc.path) && LocalFs.ID.equals(loc.fs)) return Virtual.trash();
        return loc.parent();
    }

    /** True where "up" has nowhere to go. */
    public boolean isRoot(Loc loc) {
        if (Virtual.isSearch(loc)) return false;
        if (loc.path.equals("/")) return true;
        if (!LocalFs.ID.equals(loc.fs)) return false;
        Volume v = volumeOf(loc.path);
        return v != null && v.path.equals(loc.path);
    }
}
