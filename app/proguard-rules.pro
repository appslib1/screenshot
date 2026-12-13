# Add project specific ProGuard rules here.
# You can control the set of applied configuration files using the
# proguardFiles setting in build.gradle.
#
# For more details, see
#   http://developer.android.com/guide/developing/tools/proguard.html

# If your project uses WebView with JS, uncomment the following
# and specify the fully qualified class name to the JavaScript interface
# class:
#-keepclassmembers class fqcn.of.javascript.interface.for.webview {
#   public *;
#}

# Keep line numbers so Play Console crash/ANR stack traces stay readable
# after R8 renames classes; hide original source file names.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Room (pulled transitively by WorkManager via play-services-ads) uses
# reflection to instantiate the generated *_Impl class via Class.newInstance(),
# which R8 cannot see. Without this rule R8 strips the no-arg constructor of
# WorkDatabase_Impl and Room throws at startup:
#   "Failed to create an instance of androidx.work.impl.WorkDatabase"
# Thrown from androidx.startup.InitializationProvider → kills the process
# before Application.onCreate() runs. Keep every RoomDatabase subclass's
# no-arg ctor.
-keep class * extends androidx.room.RoomDatabase {
    <init>();
}