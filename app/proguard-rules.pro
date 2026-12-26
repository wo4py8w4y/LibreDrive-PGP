# Keep Kotlinx Serialization generated serializers and metadata
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt

-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# Keep Drive and Auth DTOs
-keep class org.libredrive.app.data.drive.** { *; }
-keep class org.libredrive.app.data.auth.** { *; }
-keep class org.libredrive.app.domain.model.** { *; }

-keep,includedescriptorclasses class org.libredrive.app.**$$serializer { *; }
-keepclassmembers class org.libredrive.app.** {
    *** Companion;
}
-keepclasseswithmembers class org.libredrive.app.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# Bouncy Castle OpenPGP (pure Bc* lightweight APIs)
-keep class org.libredrive.app.security.pgp.** { *; }
-dontwarn org.bouncycastle.**
-dontwarn javax.naming.**

