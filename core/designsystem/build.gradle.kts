plugins {
    id("zxilly.android.library")
    id("zxilly.android.compose")
}

android.namespace = "dev.zxilly.freeclipfinder.designsystem"

dependencies {
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.core.ktx)
}
