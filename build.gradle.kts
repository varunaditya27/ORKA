plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.android.test) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.hilt) apply false
}

// The Android that Robolectric runs the tests on. Left to itself, Robolectric downloads these 200 MB
// while the tests run, without retrying or caching, and one refused request fails every screen test.
// Gradle does both, so it fetches the file and Robolectric is told to stay offline.
val robolectricAndroid: Configuration by configurations.creating { isTransitive = false }

dependencies {
    // Belongs to the Robolectric version in libs.versions.toml and to sdk=35 in robolectric.properties.
    robolectricAndroid("org.robolectric:android-all-instrumented:15-robolectric-12650502-i7")
}

val prepareRobolectric by tasks.registering(Sync::class) {
    from(robolectricAndroid)
    into(layout.buildDirectory.dir("robolectric"))
}

listOf(":app", ":data:parser").forEach { path ->
    project(path) {
        tasks.withType<Test>().configureEach {
            dependsOn(prepareRobolectric)
            systemProperty("robolectric.offline", "true")
            systemProperty("robolectric.dependency.dir", rootProject.layout.buildDirectory.dir("robolectric").get().asFile.path)
        }
    }
}
