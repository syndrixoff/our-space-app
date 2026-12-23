# libsignal calls back into these classes from native code.
-keep class org.signal.libsignal.** { *; }
-keep class org.bouncycastle.crypto.** { *; }
