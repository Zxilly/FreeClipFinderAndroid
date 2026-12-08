plugins {
    id("zxilly.android.library")
    id("zxilly.android.compose")
    id("zxilly.hilt")
}

android.namespace = "dev.zxilly.freeclipfinder.feature.settings"

dependencies {
    api(project(":core:model"))
    implementation(project(":core:designsystem"))
    implementation(project(":core:data"))
    implementation(libs.androidx.lifecycle.viewmodel.compose)
}
