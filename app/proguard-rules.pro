# Shrink unused code while keeping readable stack traces (self-hosted / single-device release).
-dontobfuscate
-keepattributes SourceFile,LineNumberTable

# Native methods and JNI callbacks in native/ghostty/jni.c.
-keepclasseswithmembernames,includedescriptorclasses class * {
    native <methods>;
}
-keep class me.leaver.rexpocket.terminal.GhosttyVt { *; }
-keep class me.leaver.rexpocket.terminal.GhosttyVt$ClipboardBridge { *; }

# JSch instantiates algorithms, channels, and auth handlers via Class.forName(config).
-keep class com.jcraft.jsch.** { *; }
-keep class me.leaver.rexpocket.core.Ed25519Signature { *; }
-keep class me.leaver.rexpocket.core.Ed25519KeyPairGen { *; }

# Optional desktop/JVM-only integrations referenced by kept JSch classes and EdDSAEngine.
-dontwarn com.sun.jna.**
-dontwarn org.apache.logging.log4j.**
-dontwarn org.ietf.jgss.**
-dontwarn org.newsclub.net.unix.**
-dontwarn org.slf4j.**
-dontwarn sun.security.x509.X509Key
