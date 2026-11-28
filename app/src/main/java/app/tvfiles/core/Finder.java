package app.tvfiles.core;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/** Searches a folder and everything inside it by name. Links to folders are not followed. */
public final class Finder {
    public static final int LIMIT = 2000;

    public static final class Result {
        public int found;
        /** Folders that could not be read. */
        public int unreadable;
        public boolean truncated;
    }

    private Finder() {}

    /** Plain text matches anywhere in a name; "*" and "?" are wildcards for the whole name. */
    static Pattern pattern(String query) {
        boolean wildcard = query.indexOf('*') >= 0 || query.indexOf('?') >= 0;
        StringBuilder b = new StringBuilder();
        for (char c : query.toLowerCase(Locale.ROOT).toCharArray()) {
            if (c == '*') b.append(".*");
            else if (c == '?') b.append('.');
            else b.append(Pattern.quote(String.valueOf(c)));
        }
        return Pattern.compile(wildcard ? b.toString() : ".*" + b + ".*", Pattern.DOTALL);
    }

    /** Calls found with each batch of matches, nearest folders first. */
    public static Result run(Fs fs, Loc base, String query, boolean hidden, Progress progress,
            Consumer<List<Entry>> found) throws IOException {
        Pattern match = pattern(query);
        Result result = new Result();
        Deque<String> folders = new ArrayDeque<>();
        folders.add(base.path);
        boolean first = true;
        while (!folders.isEmpty()) {
            progress.check();
            String folder = folders.poll();
            List<Entry> children;
            try {
                children = fs.list(folder);
            } catch (IOException e) {
                if (first) throw e;
                result.unreadable++;
                continue;
            }
            first = false;
            List<Entry> batch = new ArrayList<>();
            for (Entry e : children) {
                if (e.name.equals(Trash.DIR) || FileSink.isTempName(e.name)) continue;
                if (!hidden && e.name.startsWith(".")) continue;
                String path = PathUtil.join(folder, e.name);
                if (match.matcher(e.name.toLowerCase(Locale.ROOT)).matches()) {
                    batch.add(Entry.gathered(new Loc(base.fs, path), e.name, folder, e.dir, e.size,
                            e.modified, e.link));
                    if (++result.found >= LIMIT) {
                        result.truncated = true;
                        found.accept(batch);
                        return result;
                    }
                }
                if (e.dir && !e.link) folders.add(path);
            }
            if (!batch.isEmpty()) found.accept(batch);
        }
        return result;
    }
}
