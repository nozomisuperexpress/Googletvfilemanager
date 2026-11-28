package app.tvfiles.localsend;

import app.tvfiles.core.Json;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Map;

/** Metadata for one file in a transfer. Folders are expressed as "folder/sub/file" names. */
public final class Item {
    public final String id;
    public final String name;
    public final long size;
    public final long modified;
    public final String sha256;

    public final String type;
    /** For a text message, the message itself. */
    public final String preview;

    public Item(String id, String name, long size, long modified, String sha256) {
        this(id, name, size, modified, sha256, "application/octet-stream", null);
    }

    private Item(String id, String name, long size, long modified, String sha256, String type,
            String preview) {
        this.type = type;
        this.preview = preview;
        this.id = id;
        this.name = name;
        this.size = size;
        this.modified = modified;
        this.sha256 = sha256;
    }

    /** A text message, sent the way LocalSend sends them. */
    public static Item message(String id, String text) {
        return new Item(id, id + ".txt", text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length,
                0, null, "text/plain", text);
    }

    public boolean isMessage() { return preview != null && type.startsWith("text"); }

    Map<String, Object> toMap() {
        Map<String, Object> m = Json.map("id", id, "fileName", name, "size", size, "fileType", type);
        if (preview != null) m.put("preview", preview);
        if (modified > 0) {
            m.put("metadata", Json.map("modified", Instant.ofEpochMilli(modified).toString()));
        }
        return m;
    }

    static Item from(String id, Map<String, Object> m) {
        String name = Json.string(m, "fileName", null);
        long size = Json.number(m, "size", -1);
        if (name == null || size < 0) throw new IllegalArgumentException("Bad file entry");
        long modified = 0;
        Object meta = m.get("metadata");
        if (meta instanceof Map) {
            String text = Json.string(Json.object(meta), "modified", null);
            if (text != null) {
                try {
                    modified = Instant.parse(text).toEpochMilli();
                } catch (DateTimeParseException | ArithmeticException ignored) {
                    // The time is optional.
                }
            }
        }
        return new Item(id, name, size, modified, Json.string(m, "sha256", null),
                Json.string(m, "fileType", "application/octet-stream"), Json.string(m, "preview", null));
    }
}
