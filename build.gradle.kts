plugins {
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.jvm) apply false
}

allprojects {
    group = "app.custom.scheduled"
    version = "1.0.0"
}
