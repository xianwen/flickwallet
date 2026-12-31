plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "app.flickwallet.data"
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

    testOptions {
        unitTests.isIncludeAndroidResources = false
    }
}

val androidPlatform = configurations.create("androidPlatform") {
    isCanBeConsumed = true
    isCanBeResolved = false
}
artifacts.add(androidPlatform.name, androidComponents.sdkComponents.bootClasspath.map { files ->
    files.single { it.asFile.name == "android.jar" }
})

val httpPlatform = configurations.create("httpPlatform") {
    isCanBeConsumed = true
    isCanBeResolved = false
}
androidComponents.onVariants(androidComponents.selector().withBuildType("debug")) { variant ->
    for (group in listOf("com.squareup.okhttp3", "com.squareup.okio")) {
        val classes = variant.compileConfiguration.incoming.artifactView {
            attributes.attribute(ArtifactTypeDefinition.ARTIFACT_TYPE_ATTRIBUTE, "android-classes-jar")
            componentFilter { it is ModuleComponentIdentifier && it.group == group }
        }.files
        artifacts.add(httpPlatform.name, providers.provider { classes.singleFile })
    }
}

dependencies {
    runtimeOnly(project(":sync-runtime", configuration = "input"))
    runtimeOnly(project(":sync-runtime", configuration = "handlers"))
    api(project(":sync-runtime", configuration = "installer"))
    api(project(":sync-runtime", configuration = "jobs"))
    api(project(":sync-runtime", configuration = "due"))
    implementation(project(":sync-runtime", configuration = "values"))
    implementation(project(":sync-runtime", configuration = "protocol"))
    api(project(":sync-runtime", configuration = "observation"))
    api(project(":sync-runtime", configuration = "facts"))
    api(project(":sync-runtime", configuration = "time"))
    runtimeOnly(project(":sync-runtime", configuration = "proof"))
    implementation(project(":sync-runtime", configuration = "assembly"))
    val lifecycle = configurations.detachedConfiguration(project(":sync-runtime", configuration = "lifecycle"))
    api(files(lifecycle))
    compileOnly(project(":sync-runtime", configuration = "engineApi"))
    testCompileOnly(project(":sync-runtime", configuration = "engineApi"))
    runtimeOnly(project(":sync-runtime"))
    compileOnly(project(":sync-runtime", configuration = "transport"))
    testCompileOnly(project(":sync-runtime", configuration = "transport"))
    runtimeOnly(project(":sync-runtime", configuration = "transport"))
    compileOnlyApi(project(":sync-runtime", configuration = "leadView"))
    compileOnlyApi(project(":sync-runtime", configuration = "platformApi"))
    api(project(":core"))
    api(libs.okhttp.android)
    implementation(libs.kotlinx.coroutines.android)

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(project(":sync-runtime", configuration = "testClock"))
    testImplementation(libs.jna)
    if (findProject(":testsupport") != null) testImplementation(project(":testsupport"))
}

val hostLibDir = project(":core-rust").layout.buildDirectory.dir("rust/host")
val dataTestForks: Int = providers.gradleProperty("flick.dataTestForks").orNull.let { raw ->
    if (raw == null) 4 else raw.trim().toIntOrNull()?.takeIf { it > 0 }
        ?: throw GradleException("-Pflick.dataTestForks must be a positive integer, got '$raw'")
}
tasks.withType<Test>().configureEach {
    (System.getenv("FLICK_CI") ?: System.getenv("CI"))?.let { systemProperty("flick.ci", it) }
    dependsOn(":core-rust:uniffiBindings")
    val dir = hostLibDir.map { it.asFile.absolutePath }
    inputs.dir(hostLibDir).withPropertyName("rustHostLib").withPathSensitivity(PathSensitivity.NONE)
    jvmArgumentProviders.add(CommandLineArgumentProvider { listOf("-Djna.library.path=${dir.get()}") })
    providers.gradleProperty("flick.liveProbe").orNull?.let { systemProperty("flick.liveProbe", it) }
    for (p in listOf("flick.probeAddress", "flick.probeMinutes", "flick.scanMinutes")) {
        providers.gradleProperty(p).orNull?.let { systemProperty(p, it) }
    }
    maxHeapSize = "2g"
    maxParallelForks = dataTestForks
    val tmp = layout.buildDirectory.dir("tmp/$name-jvm")
    doFirst { tmp.get().asFile.mkdirs() }
    jvmArgumentProviders.add(CommandLineArgumentProvider { listOf("-Djava.io.tmpdir=${tmp.get().asFile.absolutePath}") })
}
