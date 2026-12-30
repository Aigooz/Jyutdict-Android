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

# Preserve line numbers so release crash reports remain symbolizable against the
# mapping.txt uploaded by the release workflow.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# opencc4j (and its com.github.houbb.* support modules) build their segmenters
# reflectively via Class.newInstance(). Without these keep rules R8 strips the
# no-arg constructors and the app crashes at launch with InstantiationException
# while normalizing location names (see LocationOrder.normalize -> ZhConverterUtil).
-keep class com.github.houbb.** { *; }
-dontwarn com.github.houbb.**
