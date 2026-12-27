# Keep module entry class (extends XposedModule, needs public no-arg constructor).
-keep class * extends io.github.libxposed.api.XposedModule { public <init>(); }

# Rewrite java_init.list when entry classes are obfuscated.
-adaptresourcefilecontents META-INF/xposed/java_init.list

# ---------------------------------------------------------------------------
# Release shrinking is for the settings UI's libraries only (Compose,
# AndroidX). Everything that runs inside Messenger is kept byte-for-byte in
# name and shape: hooks are found and called by reflection, Xposed loads the
# entry class by name, and DexKit is used from hook code.
-dontobfuscate
-keepattributes Signature,*Annotation*,InnerClasses,EnclosingMethod,SourceFile,LineNumberTable
-keep class io.github.loukious.messengerplus.** { *; }
-keep class io.github.libxposed.** { *; }
-keep class org.luckypray.dexkit.** { *; }
-keep class kotlin.** { *; }
-keep class kotlinx.** { *; }
-dontwarn org.jspecify.annotations.**
-dontwarn javax.annotation.**
