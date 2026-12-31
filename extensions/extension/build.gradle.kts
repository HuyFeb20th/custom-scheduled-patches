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

tasks.register<Copy>("bundleExtension") {
    dependsOn("assembleRelease")
    from(layout.buildDirectory.file("outputs/aar/extension-release.aar"))
    into(layout.buildDirectory.dir("outputs/extension"))
    rename { "custom-scheduled.rve" }
}
