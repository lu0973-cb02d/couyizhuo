plugins {
    id("com.android.application")
    kotlin("android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.kc.board"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.kc.board.android"
        minSdk = 23
        targetSdk = 36
        versionCode = 10500
        versionName = "1.5.0"
        testInstrumentationRunner = "com.kc.board.qa.DeviceChecks"
        // Internet play is optional and has no built-in server. To ship a build that already knows yours:
        //   ./gradlew :app:assembleRelease -Pkboard.server=kboard.example.com:8443 -Pkboard.serverPin=<install.sh 打印的指纹>
        val server = providers.gradleProperty("kboard.server").orElse("").get().trim()
        val serverPin = providers.gradleProperty("kboard.serverPin").orElse("").get().trim()
        require(server.all { it.isLetterOrDigit() || it in ".-:" } && serverPin.all { it.isLetterOrDigit() || it in "+/=" }) {
            "kboard.server / kboard.serverPin contain unexpected characters"
        }
        buildConfigField("String", "DEFAULT_SERVER", "\"$server\"")
        buildConfigField("String", "DEFAULT_SERVER_PIN", "\"$serverPin\"")
    }

    signingConfigs {
        getByName("debug") {
            providers.environmentVariable("KBOARD_DEBUG_KEYSTORE").orNull?.let {
                storeFile = rootProject.file(it)
            }
        }
        val productionStore = providers.environmentVariable("KBOARD_RELEASE_KEYSTORE").orNull
        val testStore = providers.environmentVariable("KBOARD_TEST_RELEASE_KEYSTORE").orNull
        if (productionStore != null) {
            create("distribution") {
                storeFile = rootProject.file(productionStore)
                storePassword = providers.environmentVariable("KBOARD_RELEASE_STORE_PASSWORD").get()
                keyAlias = providers.environmentVariable("KBOARD_RELEASE_KEY_ALIAS").get()
                keyPassword = providers.environmentVariable("KBOARD_RELEASE_KEY_PASSWORD").get()
            }
        } else if (testStore != null) {
            create("distribution") {
                initWith(getByName("debug"))
                storeFile = rootProject.file(testStore)
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.findByName("distribution")
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
        resources.excludes += "/META-INF/androidx/annotation/annotation/LICENSE.txt"
        resources.excludes += "/META-INF/androidx/collection/collection/LICENSE.txt"
        resources.excludes += "nonJvmMain/default/linkdata/**"
        resources.excludes += "**/default/linkdata/**"
        resources.excludes += "**/default/**"
        resources.excludes += "/META-INF/kotlin-project-structure-metadata.json"
        resources.excludes += "/META-INF/androidx/lifecycle/lifecycle-common/LICENSE.txt"
    }
}

// Compose 1.9 publishes Android platform artifacts alongside legacy KTX
// compatibility artifacts. The platform artifacts already contain the
// corresponding classes, so keep one consistent runtime copy in the APK.
configurations.configureEach {
    exclude(group = "androidx.lifecycle", module = "lifecycle-runtime-ktx")
    exclude(group = "androidx.savedstate", module = "savedstate-ktx")
    exclude(group = "androidx.activity", module = "activity-ktx")
    exclude(group = "androidx.compose.runtime", module = "runtime-annotation-jvm")
}

// Instrumentation is loaded alongside the installed app and must see the
// same AndroidX versions that are packaged in its runtime.
configurations.matching { it.name == "debugAndroidTestCompileClasspath" || it.name == "debugAndroidTestRuntimeClasspath" }
    .configureEach { shouldResolveConsistentlyWith(configurations.getByName("debugRuntimeClasspath")) }

dependencies {
    implementation(project(":shared"))
    testImplementation("junit:junit:4.13.2")
    implementation(files("libs/zxing-core-3.5.3.jar"))
    implementation(platform("androidx.compose:compose-bom:2025.11.00"))
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.10.0")
    // Internet play: HTTPS API and WebSocket to the KBoard server (certificate pinned, see online/OnlineHttp.kt).
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
}
