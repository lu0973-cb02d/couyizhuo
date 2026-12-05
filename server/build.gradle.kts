import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    kotlin("jvm")
    kotlin("plugin.serialization")
    application
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

application {
    mainClass.set("com.kc.board.server.MainKt")
}

val ktorVersion = "3.3.1"

dependencies {
    // Rule layer, reused later for hosting games on the server.
    implementation(project(":shared"))

    implementation("io.ktor:ktor-server-core:$ktorVersion")
    implementation("io.ktor:ktor-server-netty:$ktorVersion")
    implementation("io.ktor:ktor-server-websockets:$ktorVersion")
    implementation("io.ktor:ktor-server-content-negotiation:$ktorVersion")
    implementation("io.ktor:ktor-serialization-kotlinx-json:$ktorVersion")
    implementation("io.ktor:ktor-server-status-pages:$ktorVersion")
    implementation("org.xerial:sqlite-jdbc:3.50.3.0")
    implementation("org.eclipse.angus:angus-mail:2.0.3")
    implementation("ch.qos.logback:logback-classic:1.5.18")

    testImplementation(kotlin("test-junit5"))
    testImplementation("io.ktor:ktor-server-test-host:$ktorVersion")
    testImplementation("io.ktor:ktor-client-websockets:$ktorVersion")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
}

// The room host logic is the phone's own code (pure JVM), compiled here unchanged so both sides
// always speak the same protocol and run the same rules.
val roomCoreFiles = listOf(
    "RoomModel.kt", "RoomWire.kt", "RoomAuthority.kt", "ComputerPace.kt",
    "RoomDirectory.kt", "Avatars.kt", "RoomIdentity.kt",
)
val syncRoomCore = tasks.register<Sync>("syncRoomCore") {
    from(rootProject.file("app/src/main/java/com/kc/board/net")) { include(roomCoreFiles) }
    into(layout.buildDirectory.dir("generated/roomcore/com/kc/board/net"))
}
kotlin.sourceSets["main"].kotlin.srcDir(syncRoomCore.map { layout.buildDirectory.dir("generated/roomcore").get() })

// Merge META-INF/services of every runtime jar so ServiceLoader keeps working in the fat jar.
val mergeServices = tasks.register("mergeServices") {
    val outDir = layout.buildDirectory.dir("fat-services")
    val jarFiles = configurations.runtimeClasspath.map { c -> c.filter { it.isFile && it.name.endsWith(".jar") } }
    inputs.files(jarFiles)
    outputs.dir(outDir)
    doLast {
        val merged = linkedMapOf<String, LinkedHashSet<String>>()
        jarFiles.get().forEach { f ->
            zipTree(f).matching { include("META-INF/services/*") }.visit {
                if (!isDirectory) {
                    val lines = file.readLines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
                    merged.getOrPut(relativePath.pathString) { linkedSetOf() }.addAll(lines)
                }
            }
        }
        val root = outDir.get().asFile
        root.deleteRecursively()
        merged.forEach { (path, lines) ->
            val target = File(root, path)
            target.parentFile.mkdirs()
            target.writeText(lines.joinToString("\n") + "\n")
        }
    }
}

// Single runnable jar: java -jar build/libs/kboard-server.jar
tasks.register<Jar>("fatJar") {
    group = "build"
    description = "Builds one runnable jar with all runtime dependencies."
    archiveFileName.set("kboard-server.jar")
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    dependsOn(mergeServices)
    manifest {
        attributes(
            "Main-Class" to "com.kc.board.server.MainKt",
            "Multi-Release" to "true",
        )
    }
    from(layout.buildDirectory.dir("fat-services"))
    from(sourceSets.main.get().output)
    from({
        configurations.runtimeClasspath.get().filter { it.exists() }.map { if (it.isDirectory) it else zipTree(it) }
    }) {
        exclude("META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA", "META-INF/INDEX.LIST")
        exclude("META-INF/services/**")
        exclude("module-info.class", "META-INF/versions/*/module-info.class")
    }
}
