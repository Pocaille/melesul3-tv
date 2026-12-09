// Hardware test app (T0). Separate package: installing it never touches the v1 app or the launcher.
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.pocaille.mediaplayer.hwtest"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.pocaille.mediaplayer.hwtest"
        minSdk = 21
        targetSdk = 28 // Android 9: no scoped storage, WifiManager.addNetwork still allowed
        versionCode = 1
        versionName = "0.1"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    lint { abortOnError = false; checkReleaseBuilds = false }
}

dependencies {
    implementation("androidx.media3:media3-exoplayer:1.2.1")
    implementation("androidx.media3:media3-ui:1.2.1")
}
