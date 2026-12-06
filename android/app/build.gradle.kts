plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.relevantidea.watchnav"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.relevantidea.watchnav"
        minSdk = 31   // BLUETOOTH_CONNECT runtime permission model
        targetSdk = 36
        versionCode = 1
        versionName = "0.1"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")

    testImplementation("junit:junit:4.13.2")
    // Android's org.json is a stub in JVM unit tests: use the real library there.
    testImplementation("org.json:json:20240303")
}
