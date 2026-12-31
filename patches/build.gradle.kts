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

tasks.jar {
    archiveBaseName.set("custom-scheduled-patches")
    archiveExtension.set("mpp")
    dependsOn(":extensions:extension:bundleExtension")
    from(project(":extensions:extension").layout.buildDirectory.dir("outputs/extension")) {
        into("extensions")
    }
}
