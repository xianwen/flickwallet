plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "app.flickwallet.core"
    compileSdk = 37
    compileSdkMinor = 2

    defaultConfig {
        minSdk = 31
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(project(":core-rust"))
    testImplementation(libs.junit)
    testImplementation(project(":sync-runtime", configuration = "testClock"))
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.jna)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.junit)
}

val hostLibDir = project(":core-rust").layout.buildDirectory.dir("rust/host")
tasks.withType<Test>().configureEach {
    (System.getenv("FLICK_CI") ?: System.getenv("CI"))?.let { systemProperty("flick.ci", it) }
    dependsOn(":core-rust:uniffiBindings")
    val dir = hostLibDir.map { it.asFile.absolutePath }
    inputs.dir(hostLibDir).withPropertyName("rustHostLib").withPathSensitivity(PathSensitivity.NONE)
    inputs.file(rootProject.file("rust/core/tests/vectors/cast_eip1559.txt"))
        .withPropertyName("castVectors").withPathSensitivity(PathSensitivity.NONE)
    jvmArgumentProviders.add(CommandLineArgumentProvider { listOf("-Djna.library.path=${dir.get()}") })
}
