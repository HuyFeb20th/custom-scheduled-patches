plugins {
    id("com.android.library")
}

android {
    namespace = "app.custom.scheduled"
    compileSdk = 34

    defaultConfig {
        minSdk = 26
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

val extractExtensionJar by tasks.registering(Copy::class) {
    dependsOn("assembleRelease")
    from(zipTree(layout.buildDirectory.file("outputs/aar/extension-release.aar"))) {
        include("classes.jar")
    }
    into(layout.buildDirectory.dir("intermediates/extension_jar"))
}

val dexExtension by tasks.registering(Exec::class) {
    dependsOn(extractExtensionJar)
    val inputJar = layout.buildDirectory.file("intermediates/extension_jar/classes.jar")
    val outputDir = layout.buildDirectory.dir("intermediates/extension_dex")

    inputs.file(inputJar)
    outputs.file(outputDir.map { it.file("classes.dex") })

    doFirst {
        val sdkDir = android.sdkDirectory
        val buildTools = android.buildToolsVersion
        val isWin = System.getProperty("os.name").lowercase().contains("win")
        val d8Exec = sdkDir.resolve("build-tools/$buildTools/${if (isWin) "d8.bat" else "d8"}")
        val androidJar = sdkDir.resolve("platforms/android-34/android.jar")
        outputDir.get().asFile.mkdirs()
        commandLine(
            d8Exec.absolutePath,
            "--release",
            "--min-api", "26",
            "--lib", androidJar.absolutePath,
            "--output", outputDir.get().asFile.absolutePath,
            inputJar.get().asFile.absolutePath
        )
    }
}

tasks.register<Copy>("bundleExtension") {
    dependsOn(dexExtension)
    from(layout.buildDirectory.file("intermediates/extension_dex/classes.dex"))
    into(layout.buildDirectory.dir("outputs/extension"))
    rename { "custom-scheduled.rve" }
}
