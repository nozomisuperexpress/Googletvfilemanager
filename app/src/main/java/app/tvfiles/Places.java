package app.tvfiles;

import android.content.Context;
import android.os.Environment;
import android.os.storage.StorageManager;
import android.os.storage.StorageVolume;
import app.tvfiles.core.Fs;
import app.tvfiles.core.Loc;
import app.tvfiles.core.LocalFs;
import app.tvfiles.core.PathUtil;
import app.tvfiles.smb.SmbFs;
import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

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
                SmbFs fs = new SmbFs(s.id, s.host, s.share, s.user, s.password, s.domain);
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

    private Settings.Share share(String id) {
        for (Settings.Share s : settings.shares()) if (s.id.equals(id)) return s;
        return null;
    }

    /** Short name for a tab. */
    public String title(Loc loc) {
        if (!loc.path.equals("/")) {
            Volume v = LocalFs.ID.equals(loc.fs) ? volumeOf(loc.path) : null;
            return v != null && v.path.equals(loc.path) ? v.name : PathUtil.name(loc.path);
        }
        Settings.Share s = share(loc.fs);
        return s == null ? "/" : s.label();
    }

    /** Readable full location. */
    public String describe(Loc loc) {
        if (LocalFs.ID.equals(loc.fs)) {
            Volume v = volumeOf(loc.path);
            return v == null ? loc.path : v.name + loc.path.substring(v.path.length());
        }
        Settings.Share s = share(loc.fs);
        return (s == null ? "Removed share" : s.label()) + (loc.path.equals("/") ? "" : loc.path);
    }

    /** True at the top of a volume or share, where "up" has nowhere to go. */
    public boolean isRoot(Loc loc) {
        if (loc.path.equals("/")) return true;
        if (!LocalFs.ID.equals(loc.fs)) return false;
        Volume v = volumeOf(loc.path);
        return v != null && v.path.equals(loc.path);
    }
}
