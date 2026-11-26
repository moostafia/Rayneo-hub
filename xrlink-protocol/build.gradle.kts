// The messages between the phone app (:phone-link) and the glasses app (:sample-browser). Plain Kotlin, no Android.
plugins { id("org.jetbrains.kotlin.jvm") }
kotlin { jvmToolchain(17) }
dependencies {
    testImplementation(kotlin("test-junit"))
    testImplementation("junit:junit:4.13.2")
}
