plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.android.lint)
}

java {
    sourceCompatibility = JavaVersion.VERSION_21
    targetCompatibility = JavaVersion.VERSION_21
}

tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
    compilerOptions.jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_21)
}

dependencies {
    implementation(libs.okhttp)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.org.json)
    // The SSH transport: JSch for the protocol and the pure-Java eddsa for Ed25519, which Android's
    // own security providers do not offer to JSch.
    implementation(libs.jsch)
    implementation(libs.eddsa)
    testImplementation(libs.junit)
    testImplementation(libs.okhttp.mockwebserver)
}
