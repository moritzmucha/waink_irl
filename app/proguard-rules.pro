# Keep Kotlinx Serialization models
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.waink.irl.**$$serializer { *; }
-keepclassmembers class com.waink.irl.** {
    *** Companion;
}
-keepclasseswithmembers class com.waink.irl.** {
    kotlinx.serialization.KSerializer serializer(...);
}
