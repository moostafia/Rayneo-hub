import java.net.URI

// Glasses App: your phone's screen floating in front of you, streamed by the Phone App on the phone
// (:phone-app). Head cursor + temple taps (or a pinch) control the phone; the floating keyboard types into it.
plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }

// The app adds the RayNeo X3 Pro SDK 1.1.2 Android libraries itself (checked by :xrspatial, see vendor/README.md).
val rayneoSdkDir = rootProject.file(providers.gradleProperty("rayneoSdkDir").getOrElse("vendor/rayneo-sdk-1.1.2"))

android {
    namespace = "io.github.glassesapp"
    compileSdk = 35
    defaultConfig {
        // Installed under a name on RayNeo's launcher's own keep-alive list (its BackgroundAppManager.WHITE_LIST):
        // the launcher force-stops any other app two seconds after it leaves the "front", which a tap in a
        // floating app window causes. The code's package (namespace) stays io.github.glassesapp.
        applicationId = "xzr.perfmon"
        minSdk = 30
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"
        ndk { abiFilters += "arm64-v8a" }
    }
    // The RayNeo SDK loads its native libraries from nativeLibraryDir, so they must be extracted.
    packaging { jniLibs.useLegacyPackaging = true }
    androidResources { noCompress += "task" }  // the hand model is read straight from the APK
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
}
kotlin { jvmToolchain(17) }

dependencies {
    implementation(project(":xrspatial-scene"))
    implementation(project(":xrlink-protocol"))
    // Pinch to tap: Google MediaPipe's hand tracker (runs on the glasses).
    implementation("com.google.mediapipe:tasks-vision:latest.release")
    implementation(files(rayneoSdkDir.resolve("RayNeoSDK-client.aar"), rayneoSdkDir.resolve("RayNeoOpenXRLoader.aar")))
}

// The hand tracker's model (about 8 MB), downloaded once into the app's assets on the first build.
val handModel = file("src/main/assets/hand_landmarker.task")
val downloadHandModel by tasks.registering {
    outputs.file(handModel)
    doLast {
        if (!handModel.exists()) {
            handModel.parentFile.mkdirs()
            val url = "https://storage.googleapis.com/mediapipe-models/hand_landmarker/hand_landmarker/float16/latest/hand_landmarker.task"
            URI(url).toURL().openStream().use { input -> handModel.outputStream().use { input.copyTo(it) } }
        }
    }
}
tasks.named("preBuild") { dependsOn(downloadHandModel) }
