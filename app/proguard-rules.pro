# libsignal calls back into these classes from native code.
-keep class org.signal.libsignal.** { *; }
-keep class org.bouncycastle.crypto.** { *; }

# Release builds write nothing to the system log: no hint of Tor, of timings or of errors for anyone who reads the
# phone's log over USB. (Debug builds keep their logs.)
-assumenosideeffects class android.util.Log {
    public static boolean isLoggable(java.lang.String, int);
    public static int v(...);
    public static int d(...);
    public static int i(...);
    public static int w(...);
    public static int e(...);
    public static int wtf(...);
    public static int println(...);
}
