rootProject.name = "custom-scheduled-patches"

pluginManagement {
    repositories {
        gradlePluginPortal()
        google()
        mavenCentral()
        maven { url = uri("https://maven.pkg.github.com/MorpheApp/morphe-patcher") }
    }
}

include("patches")
include("extensions:extension")
