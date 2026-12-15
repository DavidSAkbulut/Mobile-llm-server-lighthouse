import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

// Release signing: keystore.properties in the repo root (git-ignored), or the
// LIGHTHOUSE_KEYSTORE_* environment variables on CI. Without either, the release
// APK is built unsigned.
val signingProps = Properties().apply {
    val file = rootProject.file("keystore.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}
fun signingValue(key: String, env: String): String? = signingProps.getProperty(key) ?: System.getenv(env)
val releaseStoreFile = signingValue("storeFile", "LIGHTHOUSE_KEYSTORE_FILE")?.let { rootProject.file(it) }

android {
    namespace = "io.github.davidsakbulut.lighthouse"
    compileSdk = 36
    ndkVersion = "27.0.12077973"

    defaultConfig {
        applicationId = "io.github.davidsakbulut.lighthouse"
        minSdk = 28
        targetSdk = 35
        versionCode = 7
        versionName = "1.5.0"

        externalNativeBuild {
            cmake {
                arguments("-DANDROID_STL=c++_shared")
                // Measuring builds only (-PclProfiling=true): llama.cpp times every OpenCL kernel
                // and writes cl_profiling.csv into the app's files folder after each request.
                if (project.findProperty("clProfiling") == "true") arguments("-DLIGHTHOUSE_CL_PROFILING=ON")
            }
        }
    }

    signingConfigs {
        if (releaseStoreFile?.exists() == true) {
            create("release") {
                storeFile = releaseStoreFile
                storePassword = signingValue("storePassword", "LIGHTHOUSE_KEYSTORE_PASSWORD")
                keyAlias = signingValue("keyAlias", "LIGHTHOUSE_KEY_ALIAS")
                keyPassword = signingValue("keyPassword", "LIGHTHOUSE_KEY_PASSWORD")
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    buildTypes {
        // ABIs are set per build type (not in defaultConfig, where AGP would merge them in):
        // debug also builds x86_64 for the emulator; release ships only what phones run.
        debug {
            ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
            // Installs next to the release app (different signing key) instead of failing over it.
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        release {
            ndk { abiFilters += listOf("arm64-v8a") }
            signingConfigs.findByName("release")?.let { signingConfig = it }
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
    }
    packaging {
        // Keep the .so files as real files on the phone: ggml lists its library folder to pick
        // the CPU variant (dotprod, i8mm ...) that this phone supports.
        jniLibs {
            useLegacyPackaging = true
            // Only linked against at build time; the phone's own libOpenCL.so is used.
            excludes += "**/libOpenCL.so"
        }
        resources {
            excludes += listOf(
                "/META-INF/{AL2.0,LGPL2.1}",
                "/META-INF/INDEX.LIST",
                "/META-INF/io.netty.versions.properties",
                "/META-INF/versions/9/OSGI-INF/MANIFEST.MF",
                "/META-INF/DEPENDENCIES",
            )
        }
    }
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
    implementation(project(":core:core-inference"))
    implementation(project(":core:core-model"))
    implementation(project(":core:core-scheduler"))
    implementation(project(":server"))
    implementation(project(":android-app:core-design"))
    implementation(project(":android-app:feature-server"))
    implementation(project(":android-app:feature-models"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.okhttp)
    implementation(libs.kotlinx.serialization.json)

    testImplementation(libs.kotlin.test)
}
