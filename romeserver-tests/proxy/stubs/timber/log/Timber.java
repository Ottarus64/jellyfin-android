package timber.log;
public final class Timber {
    static final boolean LOG = System.getenv("RS_LOG") != null;
    private static void p(String l, String m, Object... a) { if (LOG) System.out.println(l + " " + String.format(m, a)); }
    public static void i(String m, Object... a) { p("I", m, a); }
    public static void d(String m, Object... a) { p("D", m, a); }
    public static void e(String m, Object... a) { p("E", m, a); }
    public static void e(Throwable t, String m, Object... a) { p("E", m + " " + t, a); }
}
