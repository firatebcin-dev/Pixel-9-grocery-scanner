plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

android {
    namespace = "com.firat.groceryscanner"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.firat.groceryscanner"
        minSdk = 29
        targetSdk = 34
        versionCode = 13
        versionName = "0.7.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // Supabase config injected at build time from the
        // environment (GitHub Actions secrets SUPABASE_URL /
        // SUPABASE_ANON_KEY). Empty when unset: the app then runs
        // exactly as before, fully offline. No keys in the repo.
        val supabaseUrl = (System.getenv("SUPABASE_URL") ?: "")
            .replace("\\", "").replace("\"", "")
        val supabaseAnonKey = (System.getenv("SUPABASE_ANON_KEY") ?: "")
            .replace("\\", "").replace("\"", "")
        buildConfigField("String", "SUPABASE_URL", "\"$supabaseUrl\"")
        buildConfigField("String", "SUPABASE_ANON_KEY", "\"$supabaseAnonKey\"")
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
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
        buildConfig = true
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.09.00")
    implementation(composeBom)
    androidTestImplementation(composeBom)

    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.5")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.5")
    // viewModelScope used by ScannerViewModel (M2).
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.8.5")

    // Supabase sync (0.7.0) talks to the Auth + PostgREST REST
    // APIs directly over OkHttp (below), so no supabase-kt
    // dependency is needed. The anon/publishable key arrives via
    // BuildConfig from CI secrets; RLS keeps data authenticated-only.
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    // Open Food Facts lookup (M1: model + client stub; live lookup wired in M2).
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    // --- M2: live hands-free camera. ---
    // CameraX — live view + continuous frame analysis for hands-free auto-capture.
    implementation("androidx.camera:camera-core:1.3.4")
    implementation("androidx.camera:camera-camera2:1.3.4")
    implementation("androidx.camera:camera-lifecycle:1.3.4")
    implementation("androidx.camera:camera-view:1.3.4")
    // ML Kit — on-device barcode + text recognition, works offline (M2 barcode / M3 text).
    implementation("com.google.mlkit:barcode-scanning:17.3.0")
    implementation("com.google.mlkit:text-recognition:16.0.1")

    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
