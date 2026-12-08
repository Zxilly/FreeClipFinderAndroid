plugins {
    id("zxilly.android.library")
    id("zxilly.hilt")
}

android.namespace = "dev.zxilly.freeclipfinder.ble"

dependencies {
    api(project(":core:protocol"))
    api(libs.kotlinx.coroutines.core)
    implementation(libs.androidx.core.ktx)
}
