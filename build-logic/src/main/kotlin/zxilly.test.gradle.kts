import com.android.build.api.dsl.ApplicationExtension
import com.android.build.api.dsl.LibraryExtension
import org.gradle.api.tasks.testing.Test
import org.gradle.testretry.TestRetryTaskExtension

plugins {
    id("org.gradle.test-retry")
}

tasks.withType<Test>().configureEach {
    extensions.configure<TestRetryTaskExtension>("retry") {
        // Retry once on CI so rare load-related flakes do not mask real failures locally.
        if (System.getenv("CI") != null) {
            maxRetries.set(1)
        }
    }
}

dependencies {
    add("testImplementation", project.dependency("junit"))
    add("testImplementation", project.dependency("kotlinx-coroutines-test"))
}

pluginManager.withPlugin("com.android.library") {
    extensions.configure<LibraryExtension> { testOptions.unitTests.isIncludeAndroidResources = true }
}
pluginManager.withPlugin("com.android.application") {
    extensions.configure<ApplicationExtension> { testOptions.unitTests.isIncludeAndroidResources = true }
}
