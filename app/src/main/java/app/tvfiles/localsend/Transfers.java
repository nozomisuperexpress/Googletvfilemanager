package app.tvfiles.localsend;

import app.tvfiles.core.Json;
import app.tvfiles.core.Rate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/** The transfers in progress and the history of finished ones. */
public final class Transfers {
    private static final int KEEP = 40;
    private static final int KEEP_FILES = 100;

    public enum State { WAITING, ACTIVE, DONE, FAILED, CANCELLED, DECLINED }

    public static final class File {
        public final String name;
        public final long size;
        /** Where an outgoing file comes from, for sending it again. */
        public final String source;
        public volatile long done;
        public volatile State state = State.WAITING;

        public File(String name, long size, String source) {
            this.name = name;
            this.size = size;
            this.source = source;
        }
    }

    public static final class Record {
        public final long id;
        public final boolean outgoing;
        public final String peer;
        public final String fingerprint;
        public final String ip;
        public final long started;
        public final List<File> files = new CopyOnWriteArrayList<>();
        /** Receive folder, or the storage that outgoing files come from. */
        public volatile String folder = "";
        public volatile String message = "";
        public volatile String problem = "";
        public volatile State state = State.WAITING;
        /** Files left out of a long saved list. */
        public int omitted;
        public final Rate rate = new Rate();
        /** Stops a transfer that is running; null once finished. */
        public volatile Runnable cancel;

        public Record(long id, boolean outgoing, String peer, String fingerprint, String ip, long started) {
            this.id = id;
            this.outgoing = outgoing;
            this.peer = peer;
            this.fingerprint = fingerprint;
            this.ip = ip;
            this.started = started;
        }

        public boolean running() { return state == State.WAITING || state == State.ACTIVE; }

        public long total() {
            long n = 0;
            for (File f : files) n += f.size;
            return n;
        }

        public long done() {
            long n = 0;
            for (File f : files) n += f.done;
            return n;
        }

        public int count(State s) {
            int n = 0;
            for (File f : files) if (f.state == s) n++;
            return n;
        }

        /** Marks the end, giving any unfinished file the same outcome. */
        public void finish(State outcome, String why) {
            for (File f : files) {
                if (f.state == State.WAITING || f.state == State.ACTIVE) f.state = outcome;
            }
            problem = why == null ? "" : why;
            state = outcome;
            cancel = null;
        }
    }

    private final List<Record> records = new ArrayList<>();
    private long nextId = 1;
    private volatile int version;

    /** Changes whenever a record is added, removed or finished. */
    public int version() { return version; }
    public void changed() { version++; }

    public synchronized Record add(boolean outgoing, String peer, String fingerprint, String ip, long now) {
        Record r = new Record(nextId++, outgoing, peer, fingerprint, ip, now);
        records.add(0, r);
        for (int i = records.size() - 1; i >= 0 && records.size() > KEEP; i--) {
            if (!records.get(i).running()) records.remove(i);
        }
        version++;
        return r;
    }

    /** Newest first. */
    public synchronized List<Record> list() { return new ArrayList<>(records); }

    public synchronized void clearFinished() {
        records.removeIf(r -> !r.running());
        version++;
    }

    public synchronized String save() {
        List<Object> out = new ArrayList<>();
        for (Record r : records) {
            if (r.running()) continue;
            List<Object> files = new ArrayList<>();
            int omitted = r.omitted;
            // Unfinished files are kept first, so that they can be sent again.
            for (boolean finished : new boolean[] {false, true}) {
                for (File f : r.files) {
                    if ((f.state == State.DONE) != finished) continue;
                    if (files.size() >= KEEP_FILES) {
                        omitted++;
                        continue;
                    }
                    files.add(Json.map("name", f.name, "size", f.size, "source", f.source,
                            "done", f.done, "state", f.state.name()));
                }
            }
            out.add(Json.map("out", r.outgoing, "peer", r.peer, "fingerprint", r.fingerprint, "ip", r.ip,
                    "started", r.started, "folder", r.folder, "message", r.message, "problem", r.problem,
                    "state", r.state.name(), "omitted", omitted, "files", files));
        }
        return Json.write(out);
    }

    public synchronized void load(String json) {
        records.clear();
        try {
            Object saved = Json.parse(json);
            if (!(saved instanceof List)) return;
            for (Object o : (List<?>) saved) {
                Map<String, Object> m = Json.object(o);
                Record r = new Record(nextId++, Boolean.TRUE.equals(m.get("out")),
                        Json.string(m, "peer", ""), Json.string(m, "fingerprint", ""),
                        Json.string(m, "ip", ""), Json.number(m, "started", 0));
                r.folder = Json.string(m, "folder", "");
                r.message = Json.string(m, "message", "");
                r.problem = Json.string(m, "problem", "");
                r.state = State.valueOf(Json.string(m, "state", "FAILED"));
                r.omitted = (int) Json.number(m, "omitted", 0);
                if (m.get("files") instanceof List) {
                    for (Object x : (List<?>) m.get("files")) {
                        Map<String, Object> fm = Json.object(x);
                        File f = new File(Json.string(fm, "name", ""), Json.number(fm, "size", 0),
                                Json.string(fm, "source", null));
                        f.done = Json.number(fm, "done", 0);
                        f.state = State.valueOf(Json.string(fm, "state", "FAILED"));
                        r.files.add(f);
                    }
                }
                records.add(r);
            }
        } catch (IllegalArgumentException ignored) {
            // Unreadable history is dropped.
        }
        version++;
    }
}
