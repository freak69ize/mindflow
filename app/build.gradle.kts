plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.mindflow.tv"
    compileSdk = 35

    val secretProps = java.util.Properties()
    val secretFile = rootProject.file("secrets.properties")
    if (secretFile.exists()) secretFile.inputStream().use { secretProps.load(it) }
    val youtubeClientSecret = secretProps.getProperty("YOUTUBE_CLIENT_SECRET", "")

    defaultConfig {
        applicationId = "com.mindflow.tv"
        minSdk = 26
        targetSdk = 35
        versionCode = 4
        versionName = "1.0.3"
        buildConfigField("String", "YOUTUBE_CLIENT_SECRET", "\"$youtubeClientSecret\"")
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    signingConfigs {
        create("mindflow") {
            storeFile = rootProject.file("keystore/mindflow-release.jks")
            storePassword = "mindflow-release"
            keyAlias = "mindflow"
            keyPassword = "mindflow-release"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("mindflow")
        }
    }

    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.10.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("io.coil-kt:coil-compose:2.7.0")
}
