plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "app.wlanheatmap"
    compileSdk = 35

    defaultConfig {
        applicationId = "app.wlanheatmap"
        minSdk = 26
        targetSdk = 35
        // Fortlaufende Build-Nummer aus der CI; Grundlage für die Update-Erkennung.
        val build = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1
        versionCode = build
        versionName = "0.1.$build"
        // ARCore-Geräte sind praktisch alle 64-bit; spart viele MB bei ONNX Runtime.
        ndk { abiFilters += listOf("arm64-v8a") }
    }

    // Feste Signatur, damit Updates über frühere Installationen drüberinstalliert werden können.
    signingConfigs {
        getByName("debug") {
            storeFile = file("wlanheatmap.keystore")
            storePassword = "wlanheatmap"
            keyAlias = "wlanheatmap"
            keyPassword = "wlanheatmap"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
    }
    testOptions {
        unitTests.all {
            it.testLogging {
                exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
                events("failed")
            }
        }
    }
}

dependencies {
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.arcore)
    implementation(libs.onnxruntime.android)
    implementation(libs.kotlinx.serialization.json)

    testImplementation(libs.junit)
}
