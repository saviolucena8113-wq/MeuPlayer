plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "com.meuplayer"
    compileSdk = 34
    defaultConfig {
        applicationId = "com.meuplayer"
        minSdk = 26
        targetSdk = 34
        versionCode = 14
        versionName = "14.0"
    }
    signingConfigs {
        create("fixa") {
            storeFile = file("musicas.keystore")
            storePassword = "musicas123"
            keyAlias = "musicas"
            keyPassword = "musicas123"
        }
    }
    buildTypes {
        getByName("debug") { signingConfig = signingConfigs.getByName("fixa") }
        getByName("release") {
            signingConfig = signingConfigs.getByName("fixa")
            isMinifyEnabled = false
        }
    }
    lint { checkReleaseBuilds = false }
    buildFeatures { compose = true }
    composeOptions { kotlinCompilerExtensionVersion = "1.5.10" }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.02.00"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.activity:activity-compose:1.8.2")
    implementation("androidx.media3:media3-exoplayer:1.3.1")
    implementation("androidx.media3:media3-session:1.3.1")
}
