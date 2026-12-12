plugins {
    id("zxilly.android.application")
    id("zxilly.android.compose")
    id("zxilly.kotlin.serialization")
    id("zxilly.hilt")
    id("zxilly.test")
}

val mockPort = providers.gradleProperty("finderMockPort").map(String::toInt).getOrElse(0)
require(mockPort in 0..65535)

android {
    namespace = "dev.zxilly.freeclipfinder"
    defaultConfig {
        applicationId = "dev.zxilly.freeclipfinder"
        versionCode = 3
        versionName = "0.0.2"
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
    bundle.language.enableSplit = false
}

dependencies {
    implementation(project(":core:data"))
    implementation(project(":core:ble"))
    implementation(project(":core:model"))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.graphics.shapes)
    implementation(libs.androidx.lifecycle.viewmodel)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.zxing.core)
    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)
    implementation(libs.osmdroid.android)
    debugImplementation(libs.androidx.compose.ui.tooling)
}
