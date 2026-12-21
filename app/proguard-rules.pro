# Shrink unused code while keeping readable stack traces (self-hosted / single-device release).
-dontobfuscate
-keepattributes SourceFile,LineNumberTable

# Native methods and JNI callbacks in native/ghostty/jni.c.
-keepclasseswithmembernames,includedescriptorclasses class * {
    native <methods>;
}
-keep class me.leaver.rexpocket.terminal.GhosttyVt { *; }
-keep class me.leaver.rexpocket.terminal.GhosttyVt$ClipboardBridge { *; }

# JSch instantiates algorithms and auth handlers via Class.forName(config).
-keep class com.jcraft.jsch.CipherNone { <init>(); }
-keep class com.jcraft.jsch.UserAuthNone { <init>(); }
-keep class com.jcraft.jsch.UserAuthPassword { <init>(); }
-keep class com.jcraft.jsch.UserAuthPublicKey { <init>(); }
-keep class com.jcraft.jsch.UserAuthKeyboardInteractive { <init>(); }
-keep class com.jcraft.jsch.DH25519 { <init>(); }
-keep class com.jcraft.jsch.DHEC256 { <init>(); }
-keep class com.jcraft.jsch.DHEC384 { <init>(); }
-keep class com.jcraft.jsch.DHEC521 { <init>(); }
-keep class com.jcraft.jsch.DHG14256 { <init>(); }
-keep class com.jcraft.jsch.DHG16 { <init>(); }
-keep class com.jcraft.jsch.DHG18 { <init>(); }
-keep class com.jcraft.jsch.jbcrypt.JBCrypt { <init>(); }
-keep class com.jcraft.jsch.jce.** { <init>(); }
-keep class me.leaver.rexpocket.core.Ed25519Signature { *; }
-keep class me.leaver.rexpocket.core.Ed25519KeyPairGen { *; }
-keep class me.leaver.rexpocket.core.X25519KeyAgreement { *; }

# Optional desktop/JVM-only integrations referenced by kept JSch classes and EdDSAEngine.
-dontwarn com.sun.jna.**
-dontwarn org.apache.logging.log4j.**
-dontwarn org.ietf.jgss.**
-dontwarn org.newsclub.net.unix.**
-dontwarn org.slf4j.**
-dontwarn sun.security.x509.X509Key
