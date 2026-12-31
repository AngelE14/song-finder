pluginManagement { repositories { mavenCentral(); gradlePluginPortal(); google() } }
dependencyResolutionManagement { repositories { mavenCentral(); google() } }
rootProject.name = "song-finder"
include(":core", ":desktop")
// :desktop is the Windows app. It compiles the same UI and controller as :app.
// :app needs the Android SDK. :preview compiles the same app sources on a desktop JVM and renders screenshots.
val hasSdk = System.getenv("ANDROID_HOME") != null || file("local.properties").exists()
if (hasSdk) include(":app") else include(":preview")
