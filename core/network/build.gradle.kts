plugins {
    id("zxilly.kotlin.library")
    id("zxilly.test")
}

dependencies {
    api(project(":core:protocol"))
    implementation(libs.ktor.client.cio)
    implementation(libs.ktor.client.encoding)
    implementation(libs.kotlinx.coroutines.core)
    testImplementation(libs.ktor.client.mock)
    testImplementation(libs.ktor.server.cio)
}
