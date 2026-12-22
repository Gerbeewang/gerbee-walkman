# Gerbee随身听 release rules.
#
# The app has no reflection-based entry points other than the Android components declared in the
# manifest (which R8 keeps automatically) and the Parcelable/BroadcastReceiver plumbing used by the
# media session. Keep the line numbers so crash reports stay actionable.

-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# MediaSession / notification / update components referenced by the framework.
-keep class com.yearring.music.MediaButtonReceiver { *; }
-keep class com.yearring.music.AppUpdateReceiver { *; }
-keep class com.yearring.music.UpdateApkProvider { *; }

# Keep annotations used by AndroidX Media3.
-keep class androidx.media3.** { *; }
-dontwarn androidx.media3.**

# Do not warn about optional platform classes that are absent on older API levels.
-dontwarn org.checkerframework.**
