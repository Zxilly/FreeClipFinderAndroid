import com.android.build.api.dsl.ApplicationExtension

plugins {
    id("org.jetbrains.kotlin.plugin.compose")
}

pluginManager.withPlugin("com.android.application") {
    extensions.configure<ApplicationExtension> { buildFeatures.compose = true }
}

dependencies {
    add("implementation", platform(project.dependency("androidx-compose-bom")))
    for (alias in listOf(
        "androidx-compose-ui",
        "androidx-compose-material3",
        "androidx-lifecycle-runtime-compose",
        "androidx-navigation3-runtime",
        "androidx-navigation3-ui"
    )) {
        add("implementation", project.dependency(alias))
    }
}
