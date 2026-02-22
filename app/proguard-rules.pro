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

# Keep PyTorch runtime classes used by LiteModuleLoader/Tensor API.
-keep class org.pytorch.** { *; }
-dontwarn org.pytorch.**

# Keep JNI bridge and LLM runtime entry points.
-keep class com.notifsense.llm.LlamaNativeBridge { *; }
-keep class com.notifsense.llm.LlamaRuntime { *; }
-keep class com.notifsense.llm.** { *; }

# Keep service/listener/receiver classes referenced by manifest.
-keep class com.notifsense.notifications.NotifSenseNotificationListener { *; }
-keep class com.notifsense.service.NotifSenseForegroundService { *; }
-keep class com.notifsense.receiver.BootReceiver { *; }
