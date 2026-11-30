# Keep OpenCV classes
-keep class org.opencv.** { *; }
# Keep kotlinx serialization models
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
-keepclasseswithmembers class kotlinx.serialization.json.** { kotlinx.serialization.KSerializer serializer(...); }
-keep,includedescriptorclasses class com.aspflux.android.**$$serializer { *; }
-keepclassmembers class com.aspflux.android.** { *** Companion; }
