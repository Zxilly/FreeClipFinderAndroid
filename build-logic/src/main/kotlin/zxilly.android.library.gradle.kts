plugins {
    id("com.android.library")
}

android {
    compileSdk = 37
    defaultConfig.minSdk = 24
    lint.lintConfig = rootProject.file("lint.xml")

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    jvmToolchain(21)
    compilerOptions.jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
}
