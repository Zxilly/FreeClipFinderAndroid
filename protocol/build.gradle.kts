plugins {
  `java-library`
  alias(libs.plugins.kotlin.jvm)
  alias(libs.plugins.kotlin.serialization)
}

kotlin {
  jvmToolchain(21)
  compilerOptions.jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
}

java {
  sourceCompatibility = JavaVersion.VERSION_17
  targetCompatibility = JavaVersion.VERSION_17
}

dependencies {
  api(libs.kotlinx.serialization.json)
  implementation(libs.kotlinx.coroutines.core)
  implementation(libs.bouncycastle)
  api(libs.ktor.http)
  implementation(libs.ktor.client.cio)
  implementation(libs.ktor.client.encoding)
  implementation(libs.kotlinx.io.core)
  testImplementation(libs.junit)
  testImplementation(libs.kotlinx.coroutines.test)
  testImplementation(libs.ktor.client.mock)
  testImplementation(libs.ktor.server.cio)
}

tasks.register<JavaExec>("mockWalkthrough") {
  group = "verification"
  description = "Runs the local Ktor CIO fixture used by the Android debug build."
  classpath = sourceSets.test.get().runtimeClasspath
  mainClass.set("com.example.freeclipfinder.protocol.MockWalkthrough")
}
