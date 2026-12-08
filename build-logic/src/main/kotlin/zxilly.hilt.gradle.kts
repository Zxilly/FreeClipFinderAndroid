plugins {
    id("com.google.devtools.ksp")
    id("com.google.dagger.hilt.android")
}

dependencies {
    add("implementation", project.dependency("hilt-android"))
    add("ksp", project.dependency("hilt-compiler"))
}
