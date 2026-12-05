buildscript {
    repositories {
        maven { url = uri("$rootDir/.m2/repository") }
        google()
        mavenCentral()
    }
    // Kotlin 2.2 class files require D8/R8 8.10.21 or later.
    dependencies {
        classpath("com.android.tools:r8:8.10.21")
    }
}

plugins {
    id("com.android.application") version "8.9.2" apply false
    id("com.android.library") version "8.9.2" apply false
    kotlin("android") version "2.2.20" apply false
    kotlin("multiplatform") version "2.2.20" apply false
    kotlin("jvm") version "2.2.20" apply false
    kotlin("plugin.serialization") version "2.2.20" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.20" apply false
}
