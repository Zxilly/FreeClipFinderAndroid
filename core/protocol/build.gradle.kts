plugins {
    id("zxilly.kotlin.library")
    id("zxilly.kotlin.serialization")
    id("zxilly.test")
}

dependencies {
    api(project(":core:model"))
    api(libs.ktor.http)
    api(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.bouncycastle)
    implementation(libs.kotlinx.io.core)
    testImplementation(libs.ktor.server.cio)
}

tasks.register<JavaExec>("mockWalkthrough") {
    group = "verification"
    description = "Runs the local Ktor CIO fixture used by the Android debug build."
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("dev.zxilly.freeclipfinder.protocol.MockWalkthrough")
}
