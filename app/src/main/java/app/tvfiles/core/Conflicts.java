package app.tvfiles.core;

/** Decides what to do when a destination name is already taken. */
public interface Conflicts {
    enum Choice { REPLACE, SKIP, KEEP_BOTH, CANCEL }

    final class Decision {
        public final Choice choice;
        public final boolean applyToAll;
        public Decision(Choice choice, boolean applyToAll) {
            this.choice = choice;
            this.applyToAll = applyToAll;
        }
    }

    /** canReplace is false when a file and a folder share a name. */
    Decision ask(String name, Entry existing, Entry incoming, boolean canReplace);
}
