plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    id("com.jaredsburrows.license")
}

android {
    namespace = "com.v2ray.ang"
    compileSdk = 37

    defaultConfig {
        applicationId = "my.tim3.ray"
        minSdk = 24
        targetSdk = 37
        // TIM3Ray: versionName restarted at 1.0.0 for the clean release; versionCode keeps rising
        // (after 1.0.8 = 108) so a new build still installs as an update over any earlier one.
        versionCode = 125
        versionName = "1.1.1"

        // TIM3Ray: -PTEST_APP=true builds "TIM3Ray Uji", which installs beside the real app.
        if ((project.findProperty("TEST_APP") as? String).toBoolean()) applicationIdSuffix = ".uji"
        // TIM3Ray: only for the emulator test, which has no Wi-Fi hotspot: reads debug.tim3.tether.*
        buildConfigField("boolean", "HOTSPOT_TEST", (project.findProperty("HOTSPOT_TEST") as? String).toBoolean().toString())

        val abiFilterList = (properties["ABI_FILTERS"] as? String)?.split(';')
        // TIM3Ray: -PUNIVERSAL_ABIS="arm64-v8a;armeabi-v7a" builds ONE APK for every phone (named
        // TIM3Ray-<version>.apk) holding only those ABIs, instead of one APK per ABI.
        val universalAbiList = (properties["UNIVERSAL_ABIS"] as? String)
            ?.split(';')?.map { it.trim() }?.filter { it.isNotEmpty() }
        if (!universalAbiList.isNullOrEmpty()) {
            ndk { abiFilters += universalAbiList }
        }
        splits {
            abi {
                isEnable = universalAbiList.isNullOrEmpty()
                reset()
                if (!abiFilterList.isNullOrEmpty()) {
                    include(*abiFilterList.toTypedArray())
                } else {
                    // TIM3Ray: phones only (no x86 emulators) to keep APK small
                    include(
                        "arm64-v8a",
                        "armeabi-v7a"
                    )
                }
                isUniversalApk = false
            }
        }

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            // TIM3Ray: R8 on by default (upstream ships unminified). Build with -PMINIFY=false to compare.
            val minify = (project.findProperty("MINIFY") as? String ?: "true").toBoolean()
            isMinifyEnabled = minify
            isShrinkResources = minify
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    flavorDimensions.add("distribution")
    productFlavors {
        create("fdroid") {
            dimension = "distribution"
            applicationIdSuffix = ".fdroid"
            buildConfigField("String", "DISTRIBUTION", "\"F-Droid\"")
        }
        create("playstore") {
            dimension = "distribution"
            buildConfigField("String", "DISTRIBUTION", "\"Play Store\"")
        }
    }

    sourceSets {
        getByName("main") {
            jniLibs.srcDirs("libs")
        }
        if ((project.findProperty("TEST_APP") as? String).toBoolean()) {
            getByName("playstore") { res.srcDirs("src/uji/res") }
        }
    }

    compileOptions {
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlin {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }

    applicationVariants.all {
        val variant = this
        val isFdroid = variant.productFlavors.any { it.name == "fdroid" }
        if (isFdroid) {
            val versionCodes =
                mapOf(
                    "armeabi-v7a" to 2, "arm64-v8a" to 1, "x86" to 4, "x86_64" to 3, "universal" to 0
                )

            variant.outputs
                .map { it as com.android.build.gradle.internal.api.ApkVariantOutputImpl }
                .forEach { output ->
                    val abi = output.getFilter("ABI") ?: "universal"
                    output.outputFileName = "TIM3Ray_${variant.versionName}-fdroid_${abi}.apk"
                    if (versionCodes.containsKey(abi)) {
                        output.versionCodeOverride =
                            (100 * variant.versionCode + versionCodes[abi]!!).plus(5000000)
                    } else {
                        return@forEach
                    }
                }
        } else {
            val versionCodes =
                mapOf("armeabi-v7a" to 4, "arm64-v8a" to 4, "x86" to 4, "x86_64" to 4, "universal" to 4)

            variant.outputs
                .map { it as com.android.build.gradle.internal.api.ApkVariantOutputImpl }
                .forEach { output ->
                    val abi = if (output.getFilter("ABI") != null)
                        output.getFilter("ABI")
                    else
                        "universal"

                    // TIM3Ray: the single all-phones APK gets the clean name TIM3Ray-<version>.apk
                    output.outputFileName = if (abi == "universal") {
                        "TIM3Ray-${variant.versionName}.apk"
                    } else {
                        "TIM3Ray_${variant.versionName}_${abi}.apk"
                    }
                    if (versionCodes.containsKey(abi)) {
                        output.versionCodeOverride =
                            (1000000 * versionCodes[abi]!!).plus(variant.versionCode)
                    } else {
                        return@forEach
                    }
                }
        }
    }

    buildFeatures {
        buildConfig = true
        aidl = true
        prefab = true
        compose = true
    }

    androidResources {
        generateLocaleConfig = true
        localeFilters += listOf("en")
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
    }

    // TIM3Ray hotspot all-in-one: ADB pairing (BoringSSL) + the shell starter. src/main/cpp.
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    testOptions {
        unitTests.all {
            it.useJUnitPlatform()
            // Treat Jupiter discovery warnings as failures: JUnit 4 failed on an invalid @Test
            // method, such as one that returns a value, while Jupiter only warns and skips it.
            // The key is @API(status = EXPERIMENTAL) in JUnit 6; after a JUnit upgrade, check
            // that a temporary `@Test fun probe() = 1` still fails the unit test task.
            it.systemProperty("junit.platform.discovery.issue.severity.critical", "WARNING")
        }
    }

}

dependencies {
    // Core Libraries
    implementation(fileTree(mapOf("dir" to "libs", "include" to listOf("*.aar", "*.jar"))))

    // AndroidX Core Libraries
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)

    // Compose Libraries
    implementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(platform(libs.androidx.compose.bom))

    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.coil.compose)
    implementation(libs.coil.gif)
    implementation(libs.coil.network)

    debugImplementation(libs.androidx.compose.ui.tooling)

    // Data and Storage Libraries
    implementation(libs.mmkv.static)
    implementation(libs.gson)
    implementation(libs.okhttp)

    // Reactive and Utility Libraries
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.coroutines.core)

    // QR Code: CameraX + ZXing
    implementation(libs.camerax.core)
    implementation(libs.camerax.camera2)
    implementation(libs.camerax.lifecycle)
    implementation(libs.camerax.compose)
    implementation(libs.core) // zxing core

    // AndroidX Lifecycle and Architecture Components
    implementation(libs.lifecycle.viewmodel.ktx)
    implementation(libs.lifecycle.runtime.ktx)

    // Background Task Libraries
    implementation(libs.work.runtime.ktx)
    implementation(libs.work.multiprocess)

    // Reorderable list
    implementation(libs.reorderable)

    // TIM3Ray: SSH tunnel (core/ssh): SSH client and the loopback SOCKS5 server
    implementation(libs.sshlib)
    implementation(libs.ktor.network)
    implementation(libs.tink)

    // TIM3Ray: hotspot without setup (hotspot/): starts the helper as the shell user
    implementation(libs.shizuku.api)
    implementation(libs.shizuku.provider)
    // ADB pairing native (SPAKE2/AEAD) for the embedded starter; prefab headers + libcrypto
    implementation(libs.boringssl)
    implementation(libs.hiddenapibypass) // only used on Android 11, see AdbPairingClient
    // X.509 self-signed cert for the embedded adb TLS client (AdbKey)
    implementation(libs.bouncycastle.pkix)

    // Testing Libraries
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    testImplementation(libs.mockito.core)
    testImplementation(libs.mockito.kotlin)
    coreLibraryDesugaring(libs.desugar.jdk.libs)
}
