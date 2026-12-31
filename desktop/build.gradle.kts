plugins { kotlin("jvm"); kotlin("plugin.compose"); kotlin("plugin.serialization"); application }

fun env(name: String) = System.getenv(name)?.takeIf { it.isNotBlank() }
val code = env("GITHUB_RUN_NUMBER")?.toInt() ?: 1
val os = if (System.getProperty("os.name").startsWith("Windows")) "windows" else "linux"

dependencies {
    implementation(project(":core"))
    // Same Compose generation as the Android BOM 2024.06.00 (1.6.x / material3 1.2.x).
    implementation("org.jetbrains.compose.desktop:desktop-jvm-$os-x64:1.6.11")
    implementation("org.jetbrains.compose.material3:material3-desktop:1.6.11")
    implementation("org.jetbrains.compose.material:material-icons-extended-desktop:1.6.11")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.8.1") // Dispatchers.Main
    implementation("org.xerial:sqlite-jdbc:3.46.1.3")
    implementation("javazoom:jlayer:1.0.1") // MP3; Java itself can't decode it
    implementation("net.java.dev.jna:jna-platform:5.14.0") // Windows data protection for the Spotify tokens
    testImplementation(kotlin("test"))
}
java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

// The UI and the controller are shared with Android; only platform/ differs, except for the plain Java part in Https.kt.
sourceSets.main {
    kotlin.srcDir("../app/src/main/kotlin")
    kotlin.exclude { it.file.path.replace('\\', '/').contains("/app/platform/") && it.name != "Https.kt" || it.name == "MainActivity.kt" }
}

// JetBrains publishes the same androidx.collection classes on Maven Central, see :preview.
if (System.getenv("NO_GOOGLE_MAVEN") != null) configurations.all {
    exclude("androidx.lifecycle"); exclude("androidx.annotation")
    resolutionStrategy.dependencySubstitution {
        substitute(module("androidx.collection:collection")).using(module("org.jetbrains.compose.collection-internal:collection-desktop:1.6.0-beta02"))
    }
}

application { mainClass.set("de.songfinder.desktop.MainKt") }
tasks.processResources {
    val version = mapOf("versionCode" to "$code", "updateUrl" to env("UPDATE_BASE_URL").orEmpty())
    inputs.properties(version)
    filesMatching("version.properties") { expand(version) }
}
tasks.test { useJUnitPlatform() }
