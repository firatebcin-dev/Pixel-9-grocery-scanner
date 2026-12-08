// Top-level build file — Pixel 9 Grocery Scanner, Milestone M1.
// See README.md. No Android SDK is present in the Muse VM, so this project
// is NOT compiled here. Build it in Android Studio / with the Android SDK.
plugins {
    id("com.android.application") version "8.5.2" apply false
    id("org.jetbrains.kotlin.android") version "2.0.20" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.0.20" apply false
    // M2: @Serializable models (Models.kt) and StockItem.serializer()
    // in LocalScanStore need the serialization compiler plugin.
    id("org.jetbrains.kotlin.plugin.serialization") version "2.0.20" apply false
}
