plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

val releaseKeystore: String? = providers.environmentVariable("FLICK_KEYSTORE_FILE").orNull
val unsignedRelease: Boolean = providers.gradleProperty("flick.unsigned").orNull == "true"
check(!(unsignedRelease && releaseKeystore != null)) {
    "-Pflick.unsigned=true and FLICK_KEYSTORE_FILE are both set; choose one"
}
val internalKeystore: String? = providers.environmentVariable("FLICK_INTERNAL_KEYSTORE_FILE").orNull
val releaseShots: Boolean = providers.gradleProperty("flickReleaseShots").orNull == "true"

val appVersionName: String =
    providers.fileContents(rootProject.layout.projectDirectory.file("VERSION")).asText.get().trim()
val appVersionCode: Int = run {
    val g = Regex("""(0|[1-9][0-9]{0,2})\.(0|[1-9][0-9]?)\.(0|[1-9][0-9]?)(?:\.(0|[1-9][0-9]?))?""")
        .matchEntire(appVersionName)?.groupValues
        ?: error("VERSION must be X.Y.Z or X.Y.Z.H (no leading zeros, X below 1000, Y, Z and H below 100), not '$appVersionName'")
    g[1].toInt() * 1_000_000 + g[2].toInt() * 10_000 + g[3].toInt() * 100 + (g[4].ifEmpty { "0" }).toInt()
}

val trackedVersionCode: String =
    providers.fileContents(rootProject.layout.projectDirectory.file("VERSION_CODE")).asText.get().trim()
check(trackedVersionCode == appVersionCode.toString()) {
    "VERSION_CODE is '$trackedVersionCode', but VERSION $appVersionName gives $appVersionCode. Run: ci/app-version.sh code > VERSION_CODE"
}

check(appVersionCode > 60800) { "Version must exceed the last legacy dispatcher (60800)" }

android {
    namespace = "app.flickwallet"
    compileSdk = 37
    compileSdkMinor = 2

    defaultConfig {
        applicationId = "app.flickwallet"
        minSdk = 31
        targetSdk = 36
        versionCode = appVersionCode
        versionName = appVersionName
        buildConfigField("boolean", "MAINNET", "true")
        testInstrumentationRunner = "app.flickwallet.FlickTestRunner"
        testInstrumentationRunnerArguments["clearPackageData"] = "true"
        ndk { abiFilters += "arm64-v8a" }
        manifestPlaceholders["appLabel"] = "@string/app_name"
    }

    signingConfigs {
        if (releaseKeystore != null) {
            create("release") {
                storeFile = file(releaseKeystore)
                storePassword = providers.environmentVariable("FLICK_KEYSTORE_PASSWORD").get()
                keyAlias = providers.environmentVariable("FLICK_KEY_ALIAS").get()
                keyPassword = providers.environmentVariable("FLICK_KEY_PASSWORD").get()
            }
        }
        if (internalKeystore != null) {
            create("internal") {
                storeFile = file(internalKeystore)
                storePassword = providers.environmentVariable("FLICK_INTERNAL_KEYSTORE_PASSWORD").get()
                keyAlias = providers.environmentVariable("FLICK_INTERNAL_KEY_ALIAS").get()
                keyPassword = providers.environmentVariable("FLICK_INTERNAL_KEY_PASSWORD").get()
            }
        }
    }

    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    buildTypes {
        getByName("debug") {
            if (providers.gradleProperty("fwDevnet").orNull == "true") {
                applicationIdSuffix = ".devnet"
                buildConfigField("boolean", "MAINNET", "false")
            }
            buildConfigField("boolean", "ALLOW_CLEARTEXT_ENDPOINTS", "true")
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            buildConfigField("boolean", "ALLOW_CLEARTEXT_ENDPOINTS", "false")
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = if (unsignedRelease) null else signingConfigs.getByName(if (releaseKeystore != null) "release" else "debug")
            vcsInfo.include = false
        }
        create("staging") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName(if (releaseKeystore != null) "release" else "debug")
            matchingFallbacks += "release"
        }
        create("internal") {
            initWith(getByName("release"))
            applicationIdSuffix = ".internal"
            manifestPlaceholders["appLabel"] = "Flick Internal"
            signingConfig = signingConfigs.getByName(if (internalKeystore != null) "internal" else "debug")
            matchingFallbacks += "release"
        }
        create("benchmark") {
            initWith(getByName("release"))
            buildConfigField("boolean", "ALLOW_CLEARTEXT_ENDPOINTS", "true")
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += listOf("release")
        }
        create("profile") {
            initWith(getByName("benchmark"))
            buildConfigField("boolean", "ALLOW_CLEARTEXT_ENDPOINTS", "true")
            isMinifyEnabled = false
            isShrinkResources = false
            matchingFallbacks += listOf("benchmark", "release")
        }
    }


    sourceSets.getByName("staging").kotlin.directories.add("src/release/java")
    sourceSets.getByName("internal").kotlin.directories.add("src/release/java")

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions {
        execution = "ANDROIDX_TEST_ORCHESTRATOR"
        unitTests.isIncludeAndroidResources = true
    }

    sourceSets {
        getByName("test").kotlin.directories += "src/sharedTest/java"
        getByName("androidTest").kotlin.directories += "src/sharedTest/java"
        if (releaseShots) getByName("androidTest").kotlin.directories += "src/androidTestShots/java"
    }

    packaging {
        jniLibs.useLegacyPackaging = false
        dex.useLegacyPackaging = true
        jniLibs.keepDebugSymbols += "**/*.so"
        resources.excludes += listOf("kotlin/**", "DebugProbesKt.bin", "META-INF/androidx/**/LICENSE.txt")
    }

    androidResources {
        localeFilters += listOf("en", "es", "pt-rBR")
        ignoreAssetsPatterns += "!PublicSuffixDatabase.list"
    }
}

val androidTestUtilApks = configurations.detachedConfiguration(
    dependencies.create("${libs.androidx.test.orchestrator.get().module}:${libs.versions.androidxTestOrchestrator.get()}@apk"),
    dependencies.create("${libs.androidx.test.services.get().module}:${libs.versions.androidxTestServices.get()}@apk"),
)
tasks.register<Sync>("copyAndroidTestUtilApks") {
    from(androidTestUtilApks)
    into(layout.buildDirectory.dir("ci-test-util"))
}

dependencies {
    implementation(project(":core"))
    implementation(project(":data"))
    implementation(project(":ui"))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.profileinstaller)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.zxing.core)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.junit)
    androidTestImplementation(libs.androidx.uiautomator)
    androidTestUtil(libs.androidx.test.orchestrator)
    androidTestUtil(libs.androidx.test.services)
    if (findProject(":testsupport") != null) {
        testImplementation(project(":testsupport"))
        androidTestImplementation(project(":testsupport"))
    }
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.compose.ui.test.junit4)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(project(":sync-runtime", configuration = "testClock"))
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.jna)
}

val hostLibDir = project(":core-rust").layout.buildDirectory.dir("rust/host")
val appTestForks: Int = providers.gradleProperty("flick.appTestForks").orNull.let { raw ->
    if (raw == null) 6 else raw.trim().toIntOrNull()?.takeIf { it > 0 }
        ?: throw GradleException("-Pflick.appTestForks must be a positive integer, got '$raw'")
}
tasks.withType<Test>().configureEach {
    (System.getenv("FLICK_CI") ?: System.getenv("CI"))?.let { systemProperty("flick.ci", it) }
    dependsOn(":core-rust:uniffiBindings")
    val dir = hostLibDir.map { it.asFile.absolutePath }
    inputs.dir(hostLibDir).withPropertyName("rustHostLib").withPathSensitivity(PathSensitivity.NONE)
    jvmArgumentProviders.add(CommandLineArgumentProvider { listOf("-Djna.library.path=${dir.get()}") })
    maxHeapSize = "2g"
    maxParallelForks = appTestForks
    val tmp = layout.buildDirectory.dir("tmp/$name-jvm")
    doFirst { tmp.get().asFile.mkdirs() }
    jvmArgumentProviders.add(CommandLineArgumentProvider { listOf("-Djava.io.tmpdir=${tmp.get().asFile.absolutePath}") })
}

val dependencyAllowList = listOf(
    "org.jetbrains.kotlin:kotlin-stdlib.*", "org.jetbrains:annotations", "org.jspecify:jspecify",
    "org.jetbrains.kotlinx:kotlinx-coroutines-.*",
    "org.jetbrains.kotlinx:kotlinx-serialization-(bom|core|core-jvm)",
    "androidx.compose:compose-bom", "androidx.compose.(runtime|ui|foundation|animation):.*",
    "androidx.activity:.*", "androidx.core:.*", "androidx.lifecycle:.*", "androidx.savedstate:.*",
    "androidx.navigationevent:.*", "androidx.annotation:.*", "androidx.collection:.*", "androidx.arch.core:.*",
    "androidx.autofill:autofill", "androidx.customview:customview-poolingcontainer", "androidx.emoji2:emoji2",
    "androidx.graphics:.*", "androidx.interpolator:interpolator", "androidx.tracing:tracing",
    "androidx.versionedparcelable:versionedparcelable", "androidx.window:.*", "androidx.concurrent:concurrent-futures",
    "com.google.guava:listenablefuture",
    "androidx.startup:startup-runtime",
    "androidx.profileinstaller:profileinstaller",
    "com.squareup.okhttp3:okhttp(-android)?", "com.squareup.okio:okio(-jvm)?",
    "net.java.dev.jna:jna",
    "com.google.zxing:core",
)

abstract class CheckDependencies : DefaultTask() {
    @get:Input abstract val artifacts: ListProperty<String>
    @get:Input abstract val unresolved: ListProperty<String>
    @get:Input abstract val allowList: ListProperty<String>

    @TaskAction
    fun check() {
        check(unresolved.get().isEmpty()) { "Unresolved dependencies:\n  " + unresolved.get().joinToString("\n  ") }
        val patterns = allowList.get().map(::Regex)
        val bad = artifacts.get().filter { a -> patterns.none { it.matches(a) } }
        check(bad.isEmpty()) { "Not on the dependency allow-list:\n  " + bad.joinToString("\n  ") }
        logger.lifecycle("$name: ${artifacts.get().size} artifacts, all allowed")
    }
}

abstract class CheckManifest : DefaultTask() {
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE) abstract val manifest: RegularFileProperty

    @TaskAction
    fun check() {
        val text = manifest.get().asFile.readText()
        check("<provider" !in text) { "The merged manifest declares a <provider>" }
        logger.lifecycle("checkManifest: no <provider> in the merged manifest")
    }
}

fun org.gradle.api.artifacts.result.ResolvedComponentResult.walk(seen: MutableSet<String>, unresolved: MutableSet<String>) {
    dependencies.forEach { d ->
        when (d) {
            is org.gradle.api.artifacts.result.ResolvedDependencyResult -> {
                val id = d.selected.id
                val key = when (id) {
                    is org.gradle.api.artifacts.component.ModuleComponentIdentifier -> "${id.group}:${id.module}"
                    is org.gradle.api.artifacts.component.ProjectComponentIdentifier -> id.projectPath
                    else -> id.displayName
                }
                if (seen.add(key)) d.selected.walk(seen, unresolved)
            }
            is org.gradle.api.artifacts.result.UnresolvedDependencyResult -> unresolved += d.requested.displayName
        }
    }
}

tasks.register<CheckDependencies>("checkDependencies") {
    allowList.set(dependencyAllowList)
    val graph = configurations.named("releaseRuntimeClasspath").flatMap { c ->
        c.incoming.resolutionResult.rootComponent.map { root ->
            val seen = LinkedHashSet<String>()
            val unresolved = LinkedHashSet<String>()
            root.walk(seen, unresolved)
            seen.filter { !it.startsWith(":") }.sorted() to unresolved.sorted()
        }
    }
    artifacts.set(graph.map { it.first })
    unresolved.set(graph.map { it.second })
}

androidComponents {
    for (buildType in listOf("release", "staging", "internal")) {
        onVariants(selector().withBuildType(buildType)) { v ->
            val cap = v.name.replaceFirstChar { it.uppercase() }
            tasks.register<CheckManifest>("checkManifest$cap") { manifest.set(v.artifacts.get(com.android.build.api.artifact.SingleArtifact.MERGED_MANIFEST)) }
        }
    }
}

for (buildType in listOf("Release", "Staging", "Internal")) {
    tasks.matching { it.name == "assemble$buildType" }.configureEach {
        finalizedBy("checkDependencies", "checkManifest$buildType")
    }
}

tasks.register("buildChecks") {
    dependsOn("checkDependencies", "checkManifestRelease")
}
