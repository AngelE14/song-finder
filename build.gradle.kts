// AGP must share the class loader of the Kotlin plugins below, so it goes here and not into app/build.gradle.kts.
// Only when settings.gradle.kts found an SDK: without one Google's repository isn't needed.
buildscript {
    if (findProject(":app") != null) {
        repositories { google(); mavenCentral() }
        dependencies { classpath("com.android.tools.build:gradle:8.5.2") }
    }
}
plugins {
    kotlin("jvm") version "2.0.21" apply false
    kotlin("plugin.serialization") version "2.0.21" apply false
    kotlin("plugin.compose") version "2.0.21" apply false
}
