import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Not in the repository. Without it, release builds are unsigned.
val signing = Properties().apply {
    rootProject.file("keystore.properties").takeIf { it.exists() }?.inputStream()?.use(::load)
}

android {
    namespace = "io.github.loukious.messengerplus"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.github.loukious.messengerplus"
        minSdk = 27
        targetSdk = 35
        versionCode = 2
        versionName = "1.1"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    if (!signing.isEmpty) {
        signingConfigs.create("release") {
            storeFile = rootProject.file(signing.getProperty("storeFile"))
            storePassword = signing.getProperty("storePassword")
            keyAlias = signing.getProperty("keyAlias")
            keyPassword = signing.getProperty("keyPassword")
        }
    }

    buildTypes {
        release {
            signingConfig = signingConfigs.findByName("release")
            // R8 shrinks only third-party UI libraries (Compose, AndroidX):
            // proguard-rules.pro keeps all module code and hook libraries as is.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    // The discovery cache is keyed by module version
    // (VERSION_NAME + VERSION_CODE), so the generated BuildConfig is needed.
    buildFeatures {
        buildConfig = true
        // Settings screen (ui/) is Jetpack Compose with Material 3 Expressive.
        compose = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
    packaging {
        resources {
            merges += "META-INF/xposed/*"
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_21)
    }
}

base.archivesName.set("MessengerPlus-v${android.defaultConfig.versionName}")

dependencies {
    implementation("androidx.core:core-ktx:1.16.0")

    // Settings UI: Compose + Material 3 Expressive (large flexible app bar,
    // shape morphing, spring motion scheme).
    implementation(platform("androidx.compose:compose-bom:2025.10.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.animation:animation")
    implementation("androidx.compose.material3:material3:1.5.0-alpha18")
    implementation("androidx.graphics:graphics-shapes:1.0.1")
    implementation("androidx.activity:activity-compose:1.11.0")

    // Modern Xposed API: compileOnly — provided by the framework in-process.
    compileOnly("io.github.libxposed:api:102.0.0")

    // Service library: the settings UI's write channel into the framework's
    // remote-preferences storage (Vector/LSPosed daemon DB). The hooked app
    // reads the same group read-only via XposedInterface.getRemotePreferences.
    // 101.0.0: matches the module's targetApiVersion=101; 102.0.0 would force
    // compileSdk 37.
    implementation("io.github.libxposed:service:101.0.0")

    // Runtime dex search for hook-point discovery.
    implementation("org.luckypray:dexkit:2.3.1")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517")
    testImplementation("io.github.libxposed:api:102.0.0")
}
