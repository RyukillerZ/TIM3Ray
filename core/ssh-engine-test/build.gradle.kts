import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    kotlin("jvm") version "2.4.21"
}

// Same versions as V2rayNG/gradle/libs.versions.toml (sshlib, ktor, tink, coroutines, junit).
dependencies {
    implementation("org.connectbot.sshlib:sshlib:0.6.11")
    implementation("io.ktor:ktor-network:3.6.2")
    implementation("com.google.crypto.tink:tink:1.24.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
    testImplementation(platform("org.junit:junit-bom:6.1.3"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

sourceSets {
    main { kotlin.srcDir("../../V2rayNG/app/src/main/java/com/v2ray/ang/core/ssh") }
    test { kotlin.srcDir("../../V2rayNG/app/src/test/java/com/v2ray/ang/core/ssh") }
}

tasks.test {
    useJUnitPlatform()
    maxParallelForks = 1
    testLogging {
        events("passed", "failed", "skipped")
        showStandardStreams = true
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
