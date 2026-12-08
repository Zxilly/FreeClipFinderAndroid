import com.diffplug.gradle.spotless.SpotlessExtension

plugins {
    base
    alias(libs.plugins.spotless)
}

allprojects {
    group = "dev.zxilly"
    apply(plugin = "com.diffplug.spotless")
    extensions.configure<SpotlessExtension> {
        kotlin {
            target("src/**/*.kt")
            if (project == rootProject) target("build-logic/src/**/*.kt")
            ktlint(libs.versions.ktlint.get())
        }
        kotlinGradle {
            if (project == rootProject) {
                target("*.gradle.kts", "build-logic/*.gradle.kts", "build-logic/src/**/*.gradle.kts")
            } else {
                target("*.gradle.kts")
            }
            ktlint(libs.versions.ktlint.get())
        }
    }
}

// Run the same verification when requesting the root task by its absolute path.
tasks.named("spotlessCheck") {
    dependsOn(subprojects.map { it.path + ":spotlessCheck" })
}

tasks.named("build") {
    dependsOn(subprojects.filter { it.buildFile.isFile }.map { it.path + ":build" })
}
