# JNI: llama_jni.cpp looks these up by name (nativeX functions and TokenCallback methods).
-keep class io.github.davidsakbulut.lighthouse.inference.engines.llamacpp.** { *; }

# Ktor / kotlinx.serialization
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
-keep,includedescriptorclasses class io.github.davidsakbulut.lighthouse.**$$serializer { *; }
-keepclassmembers class io.github.davidsakbulut.lighthouse.** { *** Companion; kotlinx.serialization.KSerializer serializer(...); }
-dontwarn org.slf4j.**
-dontwarn io.ktor.**
-dontwarn javax.jmdns.**
