plugins {
    id("zxilly.android.library")
    id("zxilly.android.compose")
    id("zxilly.hilt")
}

android.namespace = "dev.zxilly.freeclipfinder.feature.devices"

dependencies {
    api(project(":core:model"))
    implementation(project(":core:designsystem"))
    implementation(project(":core:data"))
    implementation(project(":core:ble"))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
}
