package android.content;

/** Test-Stub (nur was RsConnection braucht) */
public interface SharedPreferences {
    interface Editor {
        Editor putString(String key, String value);
        Editor putBoolean(String key, boolean value);
        Editor remove(String key);
        void apply();
    }
    String getString(String key, String def);
    boolean getBoolean(String key, boolean def);
    boolean contains(String key);
    Editor edit();
}
