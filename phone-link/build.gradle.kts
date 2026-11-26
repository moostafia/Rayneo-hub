// XR Link for the phone (Samsung S25): streams the phone's screen to the glasses and carries out their taps,
// scrolls and typing. Pair with the "XR Link Glasses" app on the glasses (:xr-link).
plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }

android {
    namespace = "io.github.xrlink.phone"
    compileSdk = 35
    defaultConfig {
        applicationId = "io.github.xrlink.phone"
        minSdk = 30
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
}
kotlin { jvmToolchain(17) }

dependencies {
    implementation(project(":xrlink-protocol"))
}
