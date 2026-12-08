plugins {
    id("zxilly.android.library")
    id("zxilly.hilt")
    id("zxilly.test")
}

android.namespace = "dev.zxilly.freeclipfinder.data"

dependencies {
    api(project(":core:model"))
    api(project(":core:protocol"))
    implementation(project(":core:network"))
    api(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.io.core)
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.security.crypto)
    ksp(libs.androidx.room.compiler)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
}
