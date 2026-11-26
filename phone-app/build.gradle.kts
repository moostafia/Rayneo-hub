import java.net.URI

// Phone App (Samsung S25): streams the phone's screen to the glasses and carries out their taps,
// scrolls and typing. Pair with the Glasses App on the glasses (:glasses-app).
plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }

android {
    namespace = "io.github.phoneapp"
    compileSdk = 35
    defaultConfig {
        applicationId = "io.github.phoneapp"
        minSdk = 30
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"
        ndk { abiFilters += "arm64-v8a" }  // the speech recognizer's native code; the phone is 64-bit ARM
    }
    androidResources { noCompress += "tflite" }  // A Eye's recognition model is read straight from the APK
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
}
kotlin { jvmToolchain(17) }

dependencies {
    implementation(project(":xrlink-protocol"))
    // Local Price Finder price-search engine (Sniffing mode): looks up a product's price at nearby stores.
    implementation(project(":engine"))
    // Coroutines for the price engine's streaming search (used by A Eye's sniffing mode).
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    // Voice tapping: the Vosk speech recognizer, which runs on the phone itself (no internet, no Google speech
    // service), and JNA, which Vosk loads its native code with. Its English model is in src/main/assets/model-en-us.
    implementation("net.java.dev.jna:jna:5.18.1@aar")
    implementation("com.alphacephei:vosk-android:0.3.75@aar")
    // A Eye: Google MediaPipe runs the recognition model that names what the glasses' camera looks at (on the
    // phone's graphics chip). The same library the Glasses App uses for hand tracking.
    implementation("com.google.mediapipe:tasks-vision:latest.release")
    // The Hub (phone apps in windows of their own on the glasses): Shizuku lends Phone App the "shell" user's
    // rights to make the extra screens and send them touches. The Shizuku app must be installed and running.
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
}

// A Eye's recognition model (EfficientNet-Lite2, about 24 MB), downloaded once into the app's assets on the first build.
val eyeModel = file("src/main/assets/efficientnet_lite2.tflite")
val downloadEyeModel by tasks.registering {
    outputs.file(eyeModel)
    doLast {
        if (!eyeModel.exists()) {
            eyeModel.parentFile.mkdirs()
            val url = "https://storage.googleapis.com/mediapipe-models/image_classifier/efficientnet_lite2/float32/latest/efficientnet_lite2.tflite"
            // Into a temporary file first: a download that breaks off must not leave half a model behind.
            val part = layout.buildDirectory.file("efficientnet_lite2.tflite.part").get().asFile
            part.parentFile.mkdirs()
            val help = "A Eye's recognition model could not be downloaded from $url. Check the internet connection and build again, " +
                "or download that file yourself and save it as ${eyeModel.path}."
            try {
                val connection = URI(url).toURL().openConnection()
                connection.connectTimeout = 20_000
                connection.readTimeout = 60_000
                connection.getInputStream().use { input -> part.outputStream().use { input.copyTo(it) } }
            } catch (e: Exception) {
                throw GradleException("$help (${e})")
            }
            // The real model is about 24 MB: anything much smaller is an error page or half a download.
            if (part.length() < 10_000_000) throw GradleException("$help (what arrived was only ${part.length()} bytes)")
            part.copyTo(eyeModel, overwrite = true)
            part.delete()
        }
    }
}
tasks.named("preBuild") { dependsOn(downloadEyeModel) }
