plugins {
    alias(libs.plugins.kotlin.jvm)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
    compilerOptions.jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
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
