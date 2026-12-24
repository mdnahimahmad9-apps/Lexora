-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod

# Keep Android OS Entrypoints
-keep public class * extends android.app.Activity
-keep public class * extends android.app.Service
-keep public class * extends android.content.BroadcastReceiver
-keep public class * extends android.app.admin.DeviceAdminReceiver
-keep public class * extends android.appwidget.AppWidgetProvider
-keep public class * extends android.service.notification.NotificationListenerService
-keep public class * extends android.service.quicksettings.TileService
-keep public class * extends android.accessibilityservice.AccessibilityService
-keep public class * extends androidx.glance.appwidget.GlanceAppWidgetReceiver
-keep public class * extends androidx.work.Worker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}

# Keep ViewModels & Android AppFunctions
-keepclassmembers class * extends androidx.lifecycle.ViewModel {
    <init>(...);
}
-keep public class * extends androidx.appfunctions.AppFunctionService
-keep class com.lexora.app.agent.** { *; }
-keep @androidx.appfunctions.AppFunctionSerializable class com.lexora.app.** { *; }

# Keep JNI Native Bridge Methods (Oboe Audio & Wake DSP)
-keepclasseswithmembernames,includedescriptorclasses class com.lexora.app.engine.NativeAudioBridge {
    native <methods>;
}
-keepclasseswithmembernames,includedescriptorclasses class com.lexora.app.voice.NativeWakeBridge {
    native <methods>;
}
-keepclasseswithmembernames,includedescriptorclasses class com.lexora.app.voice.zonos.ZonosNativeBridge {
    native <methods>;
}
-keep interface com.lexora.app.voice.zonos.ZonosNativeBridge$SynthesisCallback {
    *;
}
-keep class * implements com.lexora.app.voice.zonos.ZonosNativeBridge$SynthesisCallback {
    public boolean onPcmChunk(short[], int);
}

# Keep Sherpa-ONNX (Neural TTS, KWS, Silero VAD, 3D-Speaker & Streaming ASR)
-keep class com.k2fsa.sherpa.onnx.** { *; }
-keepclassmembers class com.k2fsa.sherpa.onnx.** { *; }

# Keep Google Tink AEAD & Android Keystore Keyset Manager
-keep class com.google.crypto.tink.** { *; }
-keepclassmembers class com.google.crypto.tink.** { *; }

# Keep Google AI Edge LiteRT
-keep class com.google.ai.edge.litert.** { *; }
-keepclassmembers class com.google.ai.edge.litert.** { *; }

# Keep Tesseract4Android 5.5 OCR & Leptonica JNI Classes
-keep class com.googlecode.tesseract.** { *; }
-keepclassmembers class com.googlecode.tesseract.** { *; }
-keep class com.googlecode.leptonica.** { *; }
-keepclassmembers class com.googlecode.leptonica.** { *; }

# Keep PdfBox-Android
-keep class com.tom_roush.pdfbox.** { *; }
-keepclassmembers class com.tom_roush.fontbox.** { *; }

# Keep SQLCipher 4.x Native & Reflection Classes
-keep class net.zetetic.database.** { *; }
-keepclassmembers class net.zetetic.database.** { *; }

# Keep Enums & Room Entities
-keepclassmembers enum com.lexora.app.** {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
-keep class * extends androidx.room.RoomDatabase
-keep @androidx.room.Entity class com.lexora.app.** { *; }

# Strip verbose/debug logs in Release builds
-assumenosideeffects class android.util.Log {
    public static boolean isLoggable(java.lang.String, int);
    public static int v(...);
    public static int d(...);
    public static int i(...);
}

-dontwarn android.hardware.**
-dontwarn android.service.**
-dontwarn com.google.mlkit.genai.**
-dontwarn com.google.crypto.tink.**
-dontwarn com.google.ai.edge.litert.**
-dontwarn net.zetetic.database.**
-dontwarn com.k2fsa.sherpa.onnx.**
-dontwarn com.googlecode.tesseract.**
-dontwarn com.googlecode.leptonica.**
-dontwarn com.tom_roush.**
-dontwarn com.gemalto.jp2.**
-dontwarn org.bouncycastle.**
-dontwarn javax.imageio.**
