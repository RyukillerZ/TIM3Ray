# Add project specific ProGuard rules here.
# You can control the set of applied configuration files using the
# proguardFiles setting in build.gradle.
#
# For more details, see
#   http://developer.android.com/guide/developing/tools/proguard.html

# If your project uses WebView with JS, uncomment the following
# and specify the fully qualified class name to the JavaScript interface
# class:
#-keepclassmembers class fqcn.of.javascript.interface.for.webview {
#   public *;
#}

# Uncomment this to preserve the line number information for
# debugging stack traces.
#-keepattributes SourceFile,LineNumberTable

# If you keep the line number information, uncomment this to
# hide the original source file name.
#-renamesourcefileattribute SourceFile
# ---------------------------------------------------------------------------
# TIM3Ray: rules for R8 (upstream builds with minify off, so none existed).
# Reasoning for each block is next to it; if a release build crashes, rebuild
# with -PMINIFY=false to confirm R8 is the cause, then widen the matching rule.
# ---------------------------------------------------------------------------

# Keep stack traces readable in crash reports
-keepattributes SourceFile,LineNumberTable,Signature,InnerClasses,EnclosingMethod,*Annotation*
-renamesourcefileattribute SourceFile

# gomobile (libv2ray.aar): Go calls into Java by class/method name via the seq bridge.
-keep class go.** { *; }
-keep class libv2ray.** { *; }
-keep interface libv2ray.** { *; }

# hev-socks5-tunnel JNI registers natives on com/v2ray/ang/service/TProxyService (see compile-hevtun.sh PKGNAME)
-keep class com.v2ray.ang.service.TProxyService { *; }
-keep class com.v2ray.ang.service.TProxyService$Companion { *; }
-keepclasseswithmembernames,includedescriptorclasses class * { native <methods>; }

# Gson: config/profile models are (de)serialised by field name and stored in MMKV.
# Renaming a field would silently break saved profiles and generated Xray JSON.
-keep class com.v2ray.ang.dto.** { *; }
-keep enum com.v2ray.ang.enums.** { *; }
-keep class com.v2ray.ang.handler.StoredProfileReference { *; }
-keep class com.v2ray.ang.handler.SpeedtestManager$RemoteEndpointInfo { *; }
-keepclassmembers,allowobfuscation class * { @com.google.gson.annotations.SerializedName <fields>; }
-keep class * extends com.google.gson.TypeAdapter
-keep class * implements com.google.gson.TypeAdapterFactory
-keep class * implements com.google.gson.JsonSerializer
-keep class * implements com.google.gson.JsonDeserializer
-keep,allowobfuscation,allowshrinking class com.google.gson.reflect.TypeToken
-keep,allowobfuscation,allowshrinking class * extends com.google.gson.reflect.TypeToken

# MMKV native bridge
-keep class com.tencent.mmkv.** { *; }

# Serializable messages passed between the UI and :daemon processes via Intent extras
-keepclassmembers class * implements java.io.Serializable {
    static final long serialVersionUID;
    private static final java.io.ObjectStreamField[] serialPersistentFields;
    private void writeObject(java.io.ObjectOutputStream);
    private void readObject(java.io.ObjectInputStream);
    java.lang.Object writeReplace();
    java.lang.Object readResolve();
}

# Strip verbose/debug log calls from release builds (less work on the hot path)
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
}

# TIM3Ray hardening: make the decompiled release harder to read and edit.
# Flatten every obfuscated class into the root package and let R8 rewrite
# access modifiers for more aggressive renaming. The -keep rules above protect
# the reflection/JNI/Gson surfaces, so only internal app code is repackaged.
-repackageclasses ''
-allowaccessmodification

# TIM3Ray: keep WorkManager worker class names stable across builds, so a periodic job
# enqueued by an older version still resolves its worker after an update (R8 repackaging
# would otherwise rename it). Narrow to ListenableWorker subclasses.
-keep class * extends androidx.work.ListenableWorker {
    <init>(android.content.Context, androidx.work.WorkerParameters);
}

# TIM3Ray SSH (core/ssh): sshlib, Tink and ktor reference optional classes that are
# not on Android (annotation-only packages, the SLF4J binder, the JDK 21 KEM API that
# sshlib only probes by reflection). They are never loaded at runtime, so only silence
# R8's missing-class report; no keep rule is needed because sshlib reflects only on
# framework and JDK classes.
-dontwarn com.google.errorprone.annotations.**
-dontwarn javax.annotation.**
-dontwarn org.slf4j.impl.**
-dontwarn javax.crypto.KEM**
-dontwarn javax.crypto.spec.ChaCha20ParameterSpec
# sshlib's Ed25519 JCA provider registers its KeyFactory/KeyPairGenerator by class name built from
# Ed25519Provider::class.java.package.name; with -repackageclasses '' that package is null and the
# SSH login fails ("Package.getName() on a null object reference"). Keep the package and its classes.
-keep class org.connectbot.sshlib.crypto.ed25519.** { *; }

# TIM3Ray hotspot helper: Shizuku creates it by class name (passed at run time, so it may be renamed)
# and through one of its constructors.
-keep,allowobfuscation class com.v2ray.ang.hotspot.TetherHelper {
    <init>();
    <init>(android.content.Context);
}

# TIM3Ray embedded ADB (hotspot all-in-one): BouncyCastle builds the self-signed cert for adb TLS.
-keep class org.bouncycastle.** { *; }
-dontwarn org.bouncycastle.**
-dontwarn javax.naming.**
# PairingContext native methods are registered by the JNI lib on this exact class name.
-keep class com.v2ray.ang.hotspot.adb.PairingContext { *; }
-keepclasseswithmembernames,includedescriptorclasses class * { native <methods>; }

# BootstrapMain is launched by name (app_process) from the native starter; keep it and its main().
-keep class com.v2ray.ang.hotspot.BootstrapMain { public static void main(java.lang.String[]); }
# TetherProvider is named in the manifest; AGP keeps it, but keep call() signature stable.
-keep class com.v2ray.ang.hotspot.TetherProvider { *; }
