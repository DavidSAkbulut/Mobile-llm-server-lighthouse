# JNI: llama_jni.cpp looks these up by name (nativeX functions and TokenCallback methods).
-keep class com.januam.localllm.inference.engines.llamacpp.** { *; }

# Ktor / kotlinx.serialization
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
-keep,includedescriptorclasses class com.januam.localllm.**$$serializer { *; }
-keepclassmembers class com.januam.localllm.** { *** Companion; kotlinx.serialization.KSerializer serializer(...); }
-dontwarn org.slf4j.**
-dontwarn io.ktor.**
-dontwarn javax.jmdns.**
