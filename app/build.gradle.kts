import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Firebase client IDs for the push wake-up (public identifiers, not secrets). Without this
// file the app still builds and falls back to an always-open relay connection.
val firebase = Properties().apply {
    val f = rootProject.file("app/firebase.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
fun fb(key: String) = "\"" + (firebase.getProperty(key) ?: "") + "\""

android {
    namespace = "com.hollabackyo.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.hollabackyo.app"
        minSdk = 26
        targetSdk = 35
        // Each GitHub build gets its own number: 1.<run + 40>. The 40 keeps numbers above the
        // releases from before this repo was recreated, so updates still install.
        val buildNumber = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull()?.plus(40) ?: 1
        versionCode = buildNumber
        versionName = "1.$buildNumber"
        buildConfigField("String", "DEFAULT_RELAY", "\"https://holla-relay.insanityatitsfinest.workers.dev\"")
        buildConfigField("String", "FB_PROJECT_ID", fb("projectId"))
        buildConfigField("String", "FB_APP_ID", fb("appId"))
        buildConfigField("String", "FB_API_KEY", fb("apiKey"))
        buildConfigField("String", "FB_SENDER_ID", fb("senderId"))
    }

    // Debug builds use the key Android Studio creates on each computer.
    // Release builds from GitHub Actions are signed with a private key that only lives in the
    // repo's Actions secrets (RELEASE_KEYSTORE_BASE64, RELEASE_KEYSTORE_PASSWORD), never in git.
    val releaseStore = System.getenv("RELEASE_KEYSTORE_FILE")?.takeIf { it.isNotBlank() }
    signingConfigs {
        if (releaseStore != null) {
            create("release") {
                storeFile = file(releaseStore)
                storePassword = System.getenv("RELEASE_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("RELEASE_KEY_ALIAS")?.takeIf { it.isNotBlank() } ?: "release"
                keyPassword = System.getenv("RELEASE_KEYSTORE_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            isDebuggable = false
            // No private key means an unsigned APK, which Android won't install.
            signingConfig = signingConfigs.findByName("release")
        }
    }

    // Release builds used to be debug builds, which never ran lint. Keep it from blocking a build.
    lint {
        checkReleaseBuilds = false
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.animation:animation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")

    implementation("androidx.core:core-ktx:1.20.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.work:work-runtime-ktx:2.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")

    // Battery-friendly location for the relay fallback
    implementation("com.google.android.gms:play-services-location:21.4.0")

    // Fallback WebSocket to the relay (only used until Firebase push is set up)
    implementation("com.squareup.okhttp3:okhttp:4.12.1")

    // Push wake-up: Google's shared connection wakes the app only when someone rings
    implementation(platform("com.google.firebase:firebase-bom:33.7.0"))
    implementation("com.google.firebase:firebase-messaging")
}
