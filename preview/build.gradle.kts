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
sourceSets.main { kotlin.srcDir("../app/src/main/kotlin"); kotlin.exclude("**/MainActivity.kt") }
application { mainClass.set("ScreenshotsKt") }
