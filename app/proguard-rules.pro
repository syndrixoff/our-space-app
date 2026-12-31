# libsignal calls back into these classes from native code.
-keep class org.signal.libsignal.** { *; }
-keep class org.bouncycastle.crypto.** { *; }

# The 3D engine reads and fills these classes from native code, by name: without them she crashes, in release builds only.
-keep class com.google.android.filament.** { *; }

# The pet's model hands its reply so far to Llama.Partial.onText, found by name from native code.
-keep interface app.pocketcalc.pet.Llama$Partial { *; }
-keepclassmembers class * implements app.pocketcalc.pet.Llama$Partial { boolean onText(byte[]); }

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

# LiteRT-LM's native code finds its Kotlin classes and callbacks by name.
-keep class com.google.ai.edge.litertlm.** { *; }

# The speech library: native code finds its classes by name, and the usage reporting left out of the app is still named in it.
-keep class com.google.mediapipe.tasks.audio.** { *; }
-dontwarn com.google.android.datatransport.**
-dontwarn com.google.mediapipe.**
-dontwarn com.google.auto.value.**
