plugins {
    id("org.fcitx.fcitx5.android.lib-convention")
}

android {
    namespace = "org.fcitx.fcitx5.android.lib.handwriting_mlkit"
}

dependencies {
    api(project(":lib:common"))
    implementation(libs.mlkit.digital.ink)
    implementation(libs.kotlinx.coroutines)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}
