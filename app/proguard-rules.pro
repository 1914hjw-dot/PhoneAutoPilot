# kotlinx.serialization
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.phoneautopilot.**$$serializer { *; }
-keepclassmembers class com.phoneautopilot.** {
    *** Companion;
}
-keepclasseswithmembers class com.phoneautopilot.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# Room & SQLCipher
-keep class net.zetetic.** { *; }
-keep class androidx.room.** { *; }

# LiteRT-LM
-keep class com.google.ai.edge.litertlm.** { *; }
-dontwarn com.google.ai.edge.litertlm.**

# AIDL
-keep class com.phoneautopilot.core.llm.api.** { *; }
