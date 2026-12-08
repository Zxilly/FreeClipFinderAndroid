plugins {
    `kotlin-dsl`
}

group = "dev.zxilly"

dependencies {
    implementation("com.android.tools.build:gradle:" + libs.versions.androidGradlePlugin.get())
    implementation("org.jetbrains.kotlin:kotlin-gradle-plugin:" + libs.versions.kotlin.get())
    implementation("org.jetbrains.kotlin:compose-compiler-gradle-plugin:" + libs.versions.kotlin.get())
    implementation("org.jetbrains.kotlin:kotlin-serialization:" + libs.versions.kotlin.get())
    implementation("com.google.dagger:hilt-android-gradle-plugin:" + libs.versions.hilt.get())
    implementation("com.google.devtools.ksp:symbol-processing-gradle-plugin:" + libs.versions.ksp.get())
    implementation("org.gradle.test-retry:org.gradle.test-retry.gradle.plugin:" + libs.versions.testRetry.get())
}
