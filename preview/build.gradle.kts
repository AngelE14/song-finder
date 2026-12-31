plugins { kotlin("jvm"); kotlin("plugin.compose"); kotlin("plugin.serialization"); application }
dependencies {
    implementation(project(":core"))
    // Same Compose generation as the Android BOM 2024.06.00 (1.6.x / material3 1.2.x).
    implementation("org.jetbrains.compose.material3:material3-desktop:1.6.11")
    implementation("org.jetbrains.compose.material:material-icons-extended-desktop:1.6.11")
    implementation("org.jetbrains.compose.desktop:desktop-jvm-linux-x64:1.6.11")
    // Real Android framework API, only to type-check the platform code without an SDK.
    compileOnly("org.robolectric:android-all:14-robolectric-10818077")
}
// androidx.* exists only on Google's Maven, which the build machine may not reach. JetBrains publishes the same
// collection classes on Maven Central; lifecycle and annotations are not needed to render off-screen.
configurations.all {
    exclude("androidx.lifecycle"); exclude("androidx.annotation")
    resolutionStrategy.dependencySubstitution {
        substitute(module("androidx.collection:collection")).using(module("org.jetbrains.compose.collection-internal:collection-desktop:1.6.0-beta02"))
    }
}
sourceSets.main { kotlin.srcDir("../app/src/main/kotlin"); kotlin.exclude("**/MainActivity.kt") }
application { mainClass.set("ScreenshotsKt") }
