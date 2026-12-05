# kotlinx.serialization
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.**
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
-keepclasseswithmembers class kotlinx.serialization.json.** { kotlinx.serialization.KSerializer serializer(...); }
-keep,includedescriptorclasses class com.mia.ai.**$$serializer { *; }
-keepclassmembers class com.mia.ai.** { *** Companion; }
-keepclasseswithmembers class com.mia.ai.** { kotlinx.serialization.KSerializer serializer(...); }
# OkHttp
-dontwarn okhttp3.internal.platform.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
# Filament / gltfio / SceneView (JNI callbacks and reflection from native code)
-keep class com.google.android.filament.** { *; }
-keep class io.github.sceneview.** { *; }
-keep class dev.romainguy.kotlin.math.** { *; }
-dontwarn com.google.android.filament.**
-dontwarn io.github.sceneview.**
-dontwarn com.github.kittinunf.**
-dontwarn com.google.ar.**
# Vosk / JNA (native callbacks, reflection)
-keep class com.sun.jna.** { *; }
-keep class org.vosk.** { *; }
-dontwarn java.awt.**
-dontwarn com.sun.jna.**
