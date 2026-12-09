plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.pocaille.mediaplayer"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.pocaille.mediaplayer"
        minSdk = 21
        // 28 = Android 9 : pas de stockage cloisonné, /sdcard/MediaPlayer se lit et s'écrit librement.
        targetSdk = 28
        versionCode = 9
        versionName = "0.9-t16"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { buildConfig = true }

    // Les shaders intégrés viennent de MediaPlayer/shaders/ (source unique), copiés dans assets/shaders/ au build.
    sourceSets["main"].assets.srcDir(layout.buildDirectory.dir("generated/shaderAssets"))
}

val syncShaderAssets by tasks.registering(Sync::class) {
    from(rootProject.file("shaders")) { include("*.frag", "*.json") }
    into(layout.buildDirectory.dir("generated/shaderAssets/shaders"))
}
tasks.named("preBuild") { dependsOn(syncShaderAssets) }

dependencies {
    implementation("androidx.media3:media3-exoplayer:1.2.1")
    implementation("androidx.media3:media3-ui:1.2.1")
    implementation("com.google.zxing:core:3.5.3")   // QR code of the panel address (SHOW ADDRESS)
    testImplementation("junit:junit:4.13.2")
}
