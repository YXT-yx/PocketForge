plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// The legacy debug key is intentionally NOT committed. When it is absent (e.g. a
// fresh clone), Gradle falls back to the machine's default Android debug keystore.
val legacyDebugKeystore = (findProperty("pfDebugKeystore") as String?)
    ?.let { file(it) }
    ?.takeIf { it.exists() }
    ?: rootProject.file("keystore/legacy-debug.keystore").takeIf { it.exists() }

android {
    namespace = "com.pocketforge.agent"
    compileSdk {
        version = release(36)
    }

    signingConfigs {
        if (legacyDebugKeystore != null) {
            // Keeps APKs update-compatible with the install signed on the original
            // build machine. On a fresh clone, omit this file and use the default
            // debug key, or pass -PpfDebugKeystore=/path/to/legacy-debug.keystore.
            getByName("debug") {
                storeFile = legacyDebugKeystore
                storePassword = "android"
                keyAlias = "androiddebugkey"
                keyPassword = "android"
            }
        }
    }

    defaultConfig {
        applicationId = "com.pocketforge.agent"
        minSdk = 30
        targetSdk = 36
        // Must be greater than the versionCode of the installed app for
        // normal in-place updates (downgrades are rejected by Android).
        versionCode = 112
        versionName = "1.0.12-commercial"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
            if (legacyDebugKeystore != null) {
                signingConfig = signingConfigs.getByName("debug")
            }
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.getByName("debug")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    val isReleaseTask = gradle.startParameter.taskNames.any {
        it.contains("Release", ignoreCase = true)
    }
    if (isReleaseTask) {
        splits {
            abi {
                isEnable = true
                reset()
                include("arm64-v8a", "x86_64")
                isUniversalApk = true
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += setOf(
                "META-INF/DEPENDENCIES",
                "META-INF/INDEX.LIST",
                "META-INF/AL2.0",
                "META-INF/LGPL2.1",
                "META-INF/LICENSE*",
                "META-INF/NOTICE*",
                "META-INF/*.SF",
                "META-INF/*.DSA",
                "META-INF/*.RSA",
                "META-INF/versions/9/OSGI-INF/MANIFEST.MF",
                "OSGI-INF/**",
                "plugin.properties",
                "about.html",
                ".api_description"
            )
            pickFirsts += setOf(
                "META-INF/eclipse.inf",
                "com/tom_roush/pdfbox/resources/**"
            )
        }
        jniLibs {
            useLegacyPackaging = true
        }
    }
}

configurations.all {
    exclude(group = "org.bouncycastle", module = "bcprov-jdk15on")
    exclude(group = "org.bouncycastle", module = "bcpkix-jdk15on")
    exclude(group = "org.bouncycastle", module = "bcutil-jdk15on")
    exclude(group = "org.bouncycastle", module = "bcprov-jdk15to18")
    exclude(group = "org.bouncycastle", module = "bcpkix-jdk15to18")
    exclude(group = "org.bouncycastle", module = "bcutil-jdk15to18")
}

dependencies {
    implementation(project(":core:common"))
    implementation(project(":core:llm-gateway"))
    implementation(project(":core:memory"))
    implementation(project(":core:agent-runtime"))
    implementation(project(":capabilities:apk-builder"))
    implementation(project(":capabilities:github-vcs"))
    implementation(project(":capabilities:doc-research"))
    implementation(project(":capabilities:media-studio"))
    implementation(project(":capabilities:gui-automator"))

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.service)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.coil.compose)
    implementation("io.github.webrtc-sdk:android:125.6422.07")

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    debugImplementation(libs.androidx.compose.ui.tooling)
}
