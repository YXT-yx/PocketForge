# ==============================================================================
# PocketForge Commercial R8 / ProGuard Rules
# Preserves on-device APK compiler (ECJ/D8/ApkSigner), JGit, kotlinx.serialization,
# Wireless ADB TLS (libadb/Conscrypt), Shizuku, and ML Kit reflection entrypoints.
# ==============================================================================

# 1. On-device APK compilation & signing toolchain
-keep class org.eclipse.jdt.** { *; }
-keep class com.android.tools.r8.** { *; }
-keep class com.android.apksig.** { *; }
-keep class org.bouncycastle.** { *; }
-keep class com.pocketforge.capabilities.apkbuilder.PocketForgeVirtualPreviewHost { *; }

# 2. kotlinx.serialization models & generated serializers
-keepattributes *Annotation*, InnerClasses, Signature, EnclosingMethod
-keep,includedescriptorclasses class com.pocketforge.**$$serializer { *; }
-keepclassmembers class com.pocketforge.** {
    *** Companion;
}
-keepclasseswithmembers class com.pocketforge.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# 3. Wireless ADB TLS (libadb-android + Conscrypt) & Shizuku IPC
-keep class io.github.muntashirakon.adb.** { *; }
-keep class org.conscrypt.** { *; }
-keep class rikka.shizuku.** { *; }
-keep class moe.shizuku.** { *; }
-keep class com.pocketforge.capabilities.guiautomator.ShellVirtualDisplayService { *; }
-keep class com.pocketforge.capabilities.guiautomator.ShellVirtualDisplayDaemon { *; }
-keep class com.pocketforge.capabilities.guiautomator.ShellUiTreeInspector { *; }
-keep class com.pocketforge.capabilities.guiautomator.IShellVirtualDisplayService** { *; }

# 4. Eclipse JGit, PDFBox, ML Kit OCR & WebRTC JNI
-keep class org.eclipse.jgit.** { *; }
-keep class com.tom_roush.pdfbox.** { *; }
-keep class com.google.mlkit.** { *; }
-keep class org.webrtc.** { *; }
-dontwarn org.webrtc.**

# 5. WorkManager Workers, Room Databases & Android Services / Receivers
-keep class * extends androidx.room.RoomDatabase { *; }
-keep class androidx.work.impl.WorkDatabase_Impl { *; }
-keep class * extends androidx.work.ListenableWorker { public <init>(...); }
-keep class com.pocketforge.agent.service.** { *; }
-keep class com.pocketforge.core.memory.SleepConsolidationWorker { *; }

# 6. Suppress harmless missing desktop-JDK / optional library warnings from ECJ, D8, JGit, OkHttp
-dontwarn java.lang.management.**
-dontwarn java.lang.invoke.**
-dontwarn java.nio.file.**
-dontwarn javax.lang.model.**
-dontwarn javax.tools.**
-dontwarn javax.naming.**
-dontwarn javax.xml.**
-dontwarn org.osgi.**
-dontwarn org.eclipse.**
-dontwarn com.android.tools.r8.**
-dontwarn org.bouncycastle.**
-dontwarn org.conscrypt.**
-dontwarn org.openjsse.**
-dontwarn org.slf4j.**
-dontwarn org.apache.**
-dontwarn com.jcraft.**
-dontwarn net.i2p.**
-dontwarn sun.misc.**
-dontwarn sun.security.**
-dontwarn kotlin.annotations.jvm.**
-dontwarn com.gemalto.jp2.**
