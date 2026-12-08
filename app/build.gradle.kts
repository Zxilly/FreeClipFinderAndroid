plugins {
    id("zxilly.android.application")
    id("zxilly.android.compose")
    id("zxilly.kotlin.serialization")
    id("zxilly.hilt")
}

val mockPort = providers.gradleProperty("finderMockPort").map(String::toInt).getOrElse(0)
require(mockPort in 0..65535)

android {
    namespace = "dev.zxilly.freeclipfinder"
    defaultConfig {
        applicationId = "dev.zxilly.freeclipfinder"
        versionCode = 1
        versionName = "1.0"
    }

    buildTypes {
        debug {
            if (mockPort != 0) applicationIdSuffix = ".mock"
            buildConfigField("int", "FINDER_MOCK_PORT", mockPort.toString())
        }
        release {
            isMinifyEnabled = false
            buildConfigField("int", "FINDER_MOCK_PORT", "0")
        }
    }
    buildFeatures.buildConfig = true
}

dependencies {
    implementation(project(":core:data"))
    implementation(project(":core:ble"))
    implementation(project(":core:designsystem"))
    implementation(project(":feature:login"))
    implementation(project(":feature:devices"))
    implementation(project(":feature:bind"))
    implementation(project(":feature:settings"))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.kotlinx.serialization.json)
    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.espresso.core)
}
