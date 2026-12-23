plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
}

android {
    namespace = "com.ahmed.dawaya"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.ahmed.dawaya"
        minSdk = 29
        targetSdk = 34
        versionCode = System.getenv("DAWAYA_VERSION_CODE")?.toIntOrNull() ?: 31
        versionName = System.getenv("DAWAYA_VERSION_NAME")?.takeIf { it.isNotBlank() } ?: "1.5.0"
    }
    // Fixed signing key (from CI secrets) so updates install over old versions.
    signingConfigs {
        create("dawaya") {
            val ksPath = System.getenv("DAWAYA_KEYSTORE_PATH")
            if (ksPath != null) {
                storeFile = file(ksPath)
                storePassword = System.getenv("DAWAYA_KEYSTORE_PASSWORD")
                keyAlias = "dawaya"
                keyPassword = System.getenv("DAWAYA_KEYSTORE_PASSWORD")
            }
        }
    }
    buildTypes {
        // Ahmed asked for very light: R8 + resource shrinking even on the
        // debug-signed build we ship, so the APK stays small.
        debug {
            if (System.getenv("DAWAYA_KEYSTORE_PATH") != null)
                signingConfig = signingConfigs.getByName("dawaya")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        release {
            if (System.getenv("DAWAYA_KEYSTORE_PATH") != null)
                signingConfig = signingConfigs.getByName("dawaya")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true }
    packaging { resources { excludes += "/META-INF/{AL2.0,LGPL2.1}" } }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.09.00")
    implementation(composeBom)
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    // No icons library, no image/map/QR libraries: text glyphs + vector icon only.
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.8.1")
    val firebaseBom = platform("com.google.firebase:firebase-bom:33.7.0")
    implementation(firebaseBom)
    implementation("com.google.firebase:firebase-auth")
    implementation("com.google.firebase:firebase-firestore")
    val roomVersion = "2.6.1"
    implementation("androidx.room:room-runtime:$roomVersion")
    implementation("androidx.room:room-ktx:$roomVersion")
    ksp("androidx.room:room-compiler:$roomVersion")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}

if (file("google-services.json").exists()) {
    apply(plugin = "com.google.gms.google-services")
}
