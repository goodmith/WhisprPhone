# WhisprPhone ProGuard Rules
-keep class com.whisprphone.ime.engine.WhisperEngine { *; }
-keepclassmembers class com.whisprphone.ime.engine.WhisperEngine {
    native <methods>;
}
-keep class com.whisprphone.ime.config.** { *; }
