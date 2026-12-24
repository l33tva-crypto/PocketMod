# Keep Shizuku UserService and AIDL interfaces intact
-keep class com.pocketmod.app.shizuku.ModShellService { *; }
-keep interface com.pocketmod.app.IModShellService { *; }
-keep class com.pocketmod.app.IModShellService$** { *; }
-keep class rikka.shizuku.** { *; }

# Keep ARSCLib and apksig-android reflection targets
-keep class com.reandroid.** { *; }
-keep class com.android.apksig.** { *; }
