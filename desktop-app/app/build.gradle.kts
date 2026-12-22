plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
android {
    namespace = "app.op13.desktop"
    compileSdk = 35
    buildToolsVersion = "35.0.0"
    defaultConfig { applicationId = "app.op13.desktop"; minSdk = 34; targetSdk = 35; versionCode = 10; versionName = "1.8" }
    buildFeatures { aidl = true; buildConfig = false }
    buildTypes { release { isMinifyEnabled = false; signingConfig = signingConfigs.getByName("debug") } }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    lint { checkReleaseBuilds = false }
}
dependencies {
    // Shizuku client 12.1.0 (api, provider, aidl, shared), kept locally so the build works offline.
    implementation(fileTree("libs") { include("*.aar", "*.jar") })
}
