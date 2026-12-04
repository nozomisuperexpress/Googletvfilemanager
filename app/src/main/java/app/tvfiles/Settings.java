package app.tvfiles;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import app.tvfiles.core.Json;
import app.tvfiles.core.Loc;
import app.tvfiles.localsend.Identity;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** Saved preferences. Passwords and the private key are encrypted with the Android Keystore. */
public final class Settings {
    private static final String KEY_ALIAS = "tvfiles";

    public static final class Share {
        public String id;
        public String name = "";
        public String host = "";
        public String share = "";
        public String user = "";
        public String password = "";
        public String domain = "";
        /** The computer's network name, used to find it again if its address changes. */
        public String computer = "";

        public String label() { return name.isEmpty() ? share + " on " + host : name; }
    }

    private final SharedPreferences prefs;
    private List<Share> cachedShares;

    Settings(Context context) {
        prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE);
    }

    public boolean showHidden() { return prefs.getBoolean("hidden", false); }
    public void setShowHidden(boolean v) { prefs.edit().putBoolean("hidden", v).apply(); }

    /** Whether folders show how much they hold. */
    public boolean folderSizes() { return prefs.getBoolean("sizes", false); }
    public void setFolderSizes(boolean v) { prefs.edit().putBoolean("sizes", v).apply(); }

    /** How long OK must be held to open the actions menu. */
    public int holdMillis() { return prefs.getInt("hold", 2000); }
    public void setHoldMillis(int v) { prefs.edit().putInt("hold", v).apply(); }

    /** Empty border around the screen, in percent, for TVs that crop the picture. */
    public int margin() { return prefs.getInt("margin", 0); }
    public void setMargin(int v) { prefs.edit().putInt("margin", v).apply(); }

    public boolean sidebarNarrow() { return prefs.getBoolean("narrow", false); }
    public void setSidebarNarrow(boolean v) { prefs.edit().putBoolean("narrow", v).apply(); }

    public enum QuickSave { OFF, FAVORITES, EVERYONE }

    public QuickSave quickSave() {
        try {
            return QuickSave.valueOf(prefs.getString("quicksave", "OFF"));
        } catch (IllegalArgumentException e) {
            return QuickSave.OFF;
        }
    }
    public void setQuickSave(QuickSave v) { prefs.edit().putString("quicksave", v.name()).apply(); }

    /** The apps whose icons are in the sidebar, as package names in order. */
    public List<String> apps() {
        List<String> out = new ArrayList<>();
        for (String id : prefs.getString("apps", "").split("\n")) if (!id.isEmpty()) out.add(id);
        return out;
    }
    public void setApps(List<String> v) { prefs.edit().putString("apps", String.join("\n", v)).apply(); }

    public String favorites() { return prefs.getString("favorites", "[]"); }
    public void setFavorites(String json) { prefs.edit().putString("favorites", json).apply(); }

    public String history() { return prefs.getString("history", "[]"); }
    public void setHistory(String json) { prefs.edit().putString("history", json).apply(); }

    public String tabs() { return prefs.getString("tabs", null); }
    public void setTabs(String json) { prefs.edit().putString("tabs", json).apply(); }

    public String alias() { return prefs.getString("alias", "TV (" + Build.MODEL + ")"); }
    public void setAlias(String v) { prefs.edit().putString("alias", v).apply(); }

    public String pin() { return prefs.getString("pin", ""); }
    public void setPin(String v) { prefs.edit().putString("pin", v).apply(); }

    public boolean background() { return prefs.getBoolean("background", false); }
    public void setBackground(boolean v) { prefs.edit().putBoolean("background", v).apply(); }

    public Loc receiveFolder() {
        return Loc.parse(prefs.getString("receive", null),
                new Loc("local", "/storage/emulated/0/Download/LocalSend"));
    }
    public void setReceiveFolder(Loc v) { prefs.edit().putString("receive", v.toString()).apply(); }

    /** A fresh list each time; the decrypted entries are cached. */
    public synchronized List<Share> shares() {
        if (cachedShares != null) return new ArrayList<>(cachedShares);
        List<Share> out = new ArrayList<>();
        try {
            Object saved = Json.parse(prefs.getString("shares", "[]"));
            for (Object o : (List<?>) saved) {
                Map<String, Object> m = Json.object(o);
                Share s = new Share();
                s.id = Json.string(m, "id", "");
                s.name = Json.string(m, "name", "");
                s.host = Json.string(m, "host", "");
                s.share = Json.string(m, "share", "");
                s.user = Json.string(m, "user", "");
                s.domain = Json.string(m, "domain", "");
                s.computer = Json.string(m, "computer", "");
                try {
                    s.password = new String(decrypt(Json.string(m, "password", "")), StandardCharsets.UTF_8);
                } catch (GeneralSecurityException | IOException | IllegalArgumentException e) {
                    s.password = "";
                }
                out.add(s);
            }
        } catch (IllegalArgumentException | ClassCastException ignored) {
            // Unreadable settings are treated as empty.
        }
        cachedShares = new ArrayList<>(out);
        return out;
    }

    public synchronized void setShares(List<Share> shares) throws GeneralSecurityException, IOException {
        List<Object> out = new ArrayList<>();
        for (Share s : shares) {
            out.add(Json.map("id", s.id, "name", s.name, "host", s.host, "share", s.share,
                    "user", s.user, "domain", s.domain, "computer", s.computer,
                    "password", encrypt(s.password.getBytes(StandardCharsets.UTF_8))));
        }
        prefs.edit().putString("shares", Json.write(out)).apply();
        cachedShares = new ArrayList<>(shares);
    }

    /** Creates the LocalSend identity once and reuses it. Slow the first time. */
    public synchronized Identity identity() throws GeneralSecurityException, IOException {
        String key = prefs.getString("key", null);
        String cert = prefs.getString("cert", null);
        if (key != null && cert != null) {
            try {
                return Identity.load(decrypt(key), Base64.decode(cert, Base64.NO_WRAP));
            } catch (GeneralSecurityException | IOException | IllegalArgumentException ignored) {
                // Make a new one below.
            }
        }
        Identity identity = Identity.create();
        prefs.edit().putString("key", encrypt(identity.privateKey))
                .putString("cert", Base64.encodeToString(identity.certificate, Base64.NO_WRAP)).apply();
        return identity;
    }

    private static SecretKey secret() throws GeneralSecurityException, IOException {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        SecretKey key = (SecretKey) store.getKey(KEY_ALIAS, null);
        if (key != null) return key;
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build());
        return generator.generateKey();
    }

    private static String encrypt(byte[] plain) throws GeneralSecurityException, IOException {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, secret());
        byte[] iv = cipher.getIV();
        byte[] body = cipher.doFinal(plain);
        byte[] all = new byte[1 + iv.length + body.length];
        all[0] = (byte) iv.length;
        System.arraycopy(iv, 0, all, 1, iv.length);
        System.arraycopy(body, 0, all, 1 + iv.length, body.length);
        return Base64.encodeToString(all, Base64.NO_WRAP);
    }

    private static byte[] decrypt(String text) throws GeneralSecurityException, IOException {
        byte[] all = Base64.decode(text, Base64.NO_WRAP);
        if (all.length < 2 || all[0] <= 0 || all[0] >= all.length) {
            throw new GeneralSecurityException("Bad data");
        }
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, secret(), new GCMParameterSpec(128, all, 1, all[0]));
        return cipher.doFinal(all, 1 + all[0], all.length - 1 - all[0]);
    }
}
