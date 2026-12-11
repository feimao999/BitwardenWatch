# Keep Kotlinx Serialization models & generated serializers
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class dev.vwtotp.**$$serializer { *; }
-keepclassmembers class dev.vwtotp.** {
    *** Companion;
}
-keepclasseswithmembers class dev.vwtotp.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# Keep Wear OS services & WorkManager worker/Room database instantiated via reflection
-keep class dev.vwtotp.wear.PairingListenerService { *; }
-keep class dev.vwtotp.wear.TotpTileService { *; }
-keep class dev.vwtotp.wear.DailySyncWorker { *; }
-keep class * extends androidx.room.RoomDatabase { <init>(); }
-keep class androidx.work.impl.WorkDatabase_Impl { *; }
-keepclassmembers class * extends androidx.work.ListenableWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}
