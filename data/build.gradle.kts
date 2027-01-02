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
    inputs.file(rootProject.file("rust/core/tests/vectors/evm_networks.json"))
        .withPropertyName("evmNetworks").withPathSensitivity(PathSensitivity.NONE)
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

@CacheableTask
abstract class SqlSteps : DefaultTask() {
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val migrations: DirectoryProperty
    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    @TaskAction
    fun generate() {
        val files = migrations.get().asFile.listFiles().orEmpty().filter { it.isFile }.sortedBy { it.name }
        val names = files.map { it.name }
        val expected = List(files.size) { "%03d.sql".format(it + 1) }
        if (names != expected) throw GradleException("sql/migrations must hold 001.sql to NNN.sql with no gap or other file, got $names")
        val steps = files.map { f ->
            val text = f.readText()
            if ('\r' in text) throw GradleException("${f.name}: CR line ending")
            splitStatements(f.name, text)
        }
        val kt = StringBuilder()
        kt.append("// Generated by :data:sqlSteps from sql/migrations. Do not edit.\n")
        kt.append("package app.flickwallet.data.store\n\n")
        kt.append("internal object SqlSteps {\n    val STEPS: List<List<String>> = listOf(\n")
        for (step in steps) {
            kt.append("        listOf(\n")
            for (s in step) kt.append("            \"").append(escape(s)).append("\",\n")
            kt.append("        ),\n")
        }
        kt.append("    )\n}\n")
        val out = outputDir.get().asFile.apply { deleteRecursively() }
        val file = out.resolve("app/flickwallet/data/store/SqlSteps.kt")
        file.parentFile.mkdirs()
        file.writeText(kt.toString())
    }

    private fun splitStatements(name: String, text: String): List<String> {
        val out = mutableListOf<String>()
        var cur: MutableList<String>? = null
        text.split('\n').forEachIndexed { i, line ->
            val at = "$name:${i + 1}"
            val open = cur
            if (open == null) {
                when {
                    line.isBlank() -> return@forEachIndexed
                    line.startsWith("-- skip if:") -> cur = mutableListOf(line)
                    line.trimStart().startsWith("--") -> return@forEachIndexed
                    else -> cur = mutableListOf()
                }
                if (line.startsWith("-- skip if:")) return@forEachIndexed
            }
            val body = cur!!
            if (line.isBlank()) throw GradleException("$at: blank line inside a statement")
            if ("--" in line) throw GradleException("$at: a comment inside a statement")
            if (';' in line.dropLast(1)) throw GradleException("$at: ';' before the line end")
            if (line.endsWith(";")) {
                body.add(line.dropLast(1))
                out.add(body.joinToString("\n"))
                cur = null
            } else body.add(line)
        }
        if (cur != null) throw GradleException("$name: last statement has no ';'")
        if (out.isEmpty()) throw GradleException("$name: no statement")
        return out
    }

    private fun escape(s: String) = buildString {
        for (c in s) when (c) {
            '\\' -> append("\\\\")
            '"' -> append("\\\"")
            '$' -> append("\\$")
            '\n' -> append("\\n")
            else -> append(c)
        }
    }
}

val sqlDir = rootProject.layout.projectDirectory.dir("sql")
val sqlSteps = tasks.register<SqlSteps>("sqlSteps") {
    migrations.set(sqlDir.dir("migrations"))
    outputDir.set(layout.buildDirectory.dir("generated/sqlSteps/kotlin"))
}

androidComponents {
    onVariants { variant ->
        checkNotNull(variant.sources.kotlin).addGeneratedSourceDirectory(sqlSteps, SqlSteps::outputDir)
    }
}

tasks.withType<Test>().configureEach {
    val schema = sqlDir.file("schema.sql")
    val fixtures = sqlDir.dir("fixtures")
    inputs.file(schema).withPropertyName("sqlSchema").withPathSensitivity(PathSensitivity.RELATIVE).optional()
    inputs.dir(fixtures).withPropertyName("sqlFixtures").withPathSensitivity(PathSensitivity.RELATIVE)
    jvmArgumentProviders.add(CommandLineArgumentProvider {
        listOf("-Dflick.sqlSchema=${schema.asFile.absolutePath}", "-Dflick.sqlFixtures=${fixtures.asFile.absolutePath}")
    })
}
