// Versions: see the root build.gradle.kts.
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization") // resolves serializers at compile time, which R8 needs
}

fun env(name: String) = System.getenv(name)?.takeIf { it.isNotBlank() }
val code = env("GITHUB_RUN_NUMBER")?.toInt() ?: 1
val keystore = env("KEYSTORE_FILE")

android {
    namespace = "de.songfinder.app"
    compileSdk = 34

    defaultConfig {
        applicationId = "de.songfinder.app"
        minSdk = 26
        targetSdk = 34
        versionCode = code
        versionName = "1.0.$code"
        buildConfigField("String", "UPDATE_BASE_URL", "\"${env("UPDATE_BASE_URL").orEmpty()}\"")
    }
    buildFeatures { compose = true; buildConfig = true }
    signingConfigs {
        if (keystore != null) create("release") {
            storeFile = file(keystore)
            storePassword = env("KEYSTORE_PASSWORD")
            keyAlias = env("KEY_ALIAS")
            keyPassword = env("KEY_PASSWORD")
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release")
        }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    lint { checkReleaseBuilds = false; abortOnError = false }
    packaging { resources.excludes += "/META-INF/{AL2.0,LGPL2.1}" }
}

dependencies {
    implementation(project(":core"))
    implementation(platform("androidx.compose:compose-bom:2024.06.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.9.0")
    // Dispatchers.Main; same version as in :core.
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
}
