-keep class app.mbrowser.rust.RustBridge { *; }
-keepclasseswithmembers class app.mbrowser.rust.RustBridge { native <methods>; }
-keep class app.mbrowser.rust.RustSpeechBridge { *; }
-keepclasseswithmembers class app.mbrowser.rust.RustSpeechBridge { native <methods>; }
-keep class app.mbrowser.rust.RustPluginBridge { *; }
-keepclasseswithmembers class app.mbrowser.rust.RustPluginBridge { native <methods>; }
-keep class app.mbrowser.engine.agent.OfflineAgentNative { *; }
-keep class app.mbrowser.engine.agent.OfflineAgentNative$Cancellation { *; }
-keep interface app.mbrowser.engine.agent.OfflineAgentNative$TokenSink { *; }
-keep class app.mbrowser.engine.agent.OfflineAgentNative$StreamRunBridge { *; }
-keepattributes *Annotation*, InnerClasses
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class * {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep class com.tom_roush.pdfbox.** { *; }
-keep class com.googlecode.tesseract.** { *; }
-keep class com.googlecode.leptonica.** { *; }
-keep class ai.onnxruntime.** { *; }
-dontwarn org.bouncycastle.**
-dontwarn org.apache.commons.logging.**
-dontwarn com.gemalto.jp2.**

# R8 full mode requires explicit constructor rules for older AARs whose consumer rules omit member clauses.
-keep class * extends androidx.room.RoomDatabase {
    <init>();
}
-keep class * extends androidx.work.InputMerger {
    <init>();
}
-keep class * implements com.google.firebase.components.ComponentRegistrar {
    <init>();
}

# GeckoView DebugConfig parses gecko-config.yaml via SnakeYAML, which accesses getPackage() and JavaBean reflection.
-keep class org.yaml.snakeyaml.** { *; }
-keep class org.mozilla.gecko.util.DebugConfig { *; }
