plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.pocketforge.core.runtime"
    compileSdk {
        version = release(36)
    }
    defaultConfig {
        minSdk = 30
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    api(project(":core:common"))
    api(project(":core:llm-gateway"))
    api(project(":core:memory"))
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}
