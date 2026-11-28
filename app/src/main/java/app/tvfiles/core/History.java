package app.tvfiles.core;

import java.util.ArrayDeque;
import java.util.Deque;

/** Back and forward for one tab. */
public final class History {
    private static final int LIMIT = 50;
    private final Deque<Loc> back = new ArrayDeque<>();
    private final Deque<Loc> forward = new ArrayDeque<>();

    /** Records leaving a folder for another one. */
    public void visit(Loc from) {
        back.push(from);
        if (back.size() > LIMIT) back.removeLast();
        forward.clear();
    }

    public boolean canGoBack() { return !back.isEmpty(); }
    public boolean canGoForward() { return !forward.isEmpty(); }

    public Loc back(Loc current) {
        if (back.isEmpty()) return null;
        forward.push(current);
        return back.pop();
    }

    public Loc forward(Loc current) {
        if (forward.isEmpty()) return null;
        back.push(current);
        return forward.pop();
    }
}
