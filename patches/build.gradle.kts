plugins {
    kotlin("jvm")
}

kotlin {
    jvmToolchain(17)
    compilerOptions {
        freeCompilerArgs.add("-Xcontext-receivers")
    }
}

dependencies {
    implementation("app.morphe:morphe-patcher:1.0.0")
    implementation("com.android.tools.smali:smali-dexlib2:3.0.9")
    compileOnly("org.jetbrains.kotlin:kotlin-stdlib")
}

val patchesClassesJar by tasks.registering(Jar::class) {
    dependsOn(tasks.named("classes"))
    archiveFileName.set("patches-classes.jar")
    destinationDirectory.set(layout.buildDirectory.dir("intermediates/patches_jar"))
    from(sourceSets.main.get().output)
}

val dexPatches by tasks.registering(Exec::class) {
    dependsOn(patchesClassesJar)
    val inputJar = patchesClassesJar.flatMap { it.archiveFile }
    val outputDir = layout.buildDirectory.dir("intermediates/patches_dex")

    inputs.file(inputJar)
    outputs.file(outputDir.map { it.file("classes.dex") })

    doFirst {
        val sdkDir = listOfNotNull(
            System.getenv("ANDROID_HOME"),
            System.getenv("ANDROID_SDK_ROOT"),
            "${System.getProperty("user.home")}/Android/Sdk",
            "/usr/local/lib/android/sdk"
        ).map(::file).firstOrNull { it.exists() }
            ?: error("Android SDK not found. Please set ANDROID_HOME.")

        val isWin = System.getProperty("os.name").lowercase().contains("win")
        val d8Name = if (isWin) "d8.bat" else "d8"
        val d8Exec = sdkDir.resolve("build-tools")
            .listFiles()
            ?.filter { it.isDirectory && it.resolve(d8Name).exists() }
            ?.sortedByDescending { it.name }
            ?.firstOrNull()
            ?.resolve(d8Name)
            ?: error("Android SDK d8 tool not found under ${sdkDir.absolutePath}/build-tools")

        val androidJar = sdkDir.resolve("platforms/android-34/android.jar").takeIf { it.exists() }
            ?: sdkDir.resolve("platforms")
                .listFiles()
                ?.filter { it.isDirectory && it.resolve("android.jar").exists() }
                ?.sortedByDescending { it.name }
                ?.firstOrNull()
                ?.resolve("android.jar")
            ?: error("Android platform android.jar not found under ${sdkDir.absolutePath}/platforms")

        val outDirFile = outputDir.get().asFile
        outDirFile.mkdirs()

        val cmd = mutableListOf(
            d8Exec.absolutePath,
            "--release",
            "--min-api", "26",
            "--lib", androidJar.absolutePath,
            "--output", outDirFile.absolutePath
        )
        configurations.compileClasspath.get().files
            .filter { it.exists() }
            .forEach { dep ->
                cmd.add("--classpath")
                cmd.add(dep.absolutePath)
            }
        cmd.add(inputJar.get().asFile.absolutePath)
        commandLine(cmd)
    }
}

val generatePatchMetadata by tasks.registering {
    val metaDir = layout.buildDirectory.dir("intermediates/morphe_meta")
    outputs.dir(metaDir)
    doLast {
        val patchClassesFile = metaDir.get().asFile.resolve("META-INF/morphe/patch-classes")
        patchClassesFile.parentFile.mkdirs()
        patchClassesFile.writeText("app.custom.scheduled.patches.CustomScheduledPatchKt\n")
    }
}

tasks.jar {
    archiveBaseName.set("custom-scheduled-patches")
    archiveExtension.set("mpp")
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    dependsOn(":extensions:extension:bundleExtension", dexPatches, generatePatchMetadata)
    manifest {
        attributes(
            "Name" to "Custom Scheduled Messages",
            "Description" to "Independent offline scheduled messages running alongside HushMessenger.",
            "Version" to project.version.toString(),
            "Author" to "CustomScheduled"
        )
    }
    // Dual-runtime bundle: JVM .class files (Morphe Desktop/CLI) + classes.dex (Morphe Manager Android)
    from(sourceSets.main.get().output)
    from(layout.buildDirectory.file("intermediates/patches_dex/classes.dex"))
    from(layout.buildDirectory.dir("intermediates/morphe_meta"))
    from(rootProject.file("patches-list.json"))
    from(project(":extensions:extension").layout.buildDirectory.dir("outputs/extension")) {
        into("extensions")
    }
}

// Alias so both "./gradlew :patches:jar" and "./gradlew :patches:buildAndroid" produce the dual .mpp
tasks.register("buildAndroid") {
    dependsOn(tasks.named("jar"))
}
