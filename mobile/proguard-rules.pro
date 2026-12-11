# Keep Kotlinx Serialization models & generated serializers
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class dev.vwtotp.core.**$$serializer { *; }
-keepclassmembers class dev.vwtotp.core.** {
    *** Companion;
}
-keepclasseswithmembers class dev.vwtotp.core.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# BouncyCastle classes used for Argon2id / PBKDF2
-dontwarn org.bouncycastle.**
-keep class org.bouncycastle.crypto.generators.Argon2BytesGenerator { *; }
-keep class org.bouncycastle.crypto.params.Argon2Parameters** { *; }
