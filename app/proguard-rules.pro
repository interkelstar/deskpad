# Keep standalone UHID daemon launched by app_process
-keep class me.kelstar.deskpad.daemon.UhidDaemonMain {
    public static void main(java.lang.String[]);
}
-keep class me.kelstar.deskpad.uhid.** { *; }

# Keep embedded Wireless ADB client & crypto providers
-keep class io.github.muntashirakon.adb.** { *; }
-keep class io.github.muntashirakon.crypto.spake2.** { *; }
-keep class org.conscrypt.** { *; }
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn javax.naming.**
-dontwarn java.lang.instrument.**
