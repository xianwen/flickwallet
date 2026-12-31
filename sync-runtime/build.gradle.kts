plugins {
    id("org.jetbrains.kotlin.jvm")
}

kotlin.compilerOptions.jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

val proof by sourceSets.creating
val addressPolicy by sourceSets.creating
kotlin.sourceSets.named("addressPolicy") {
    kotlin.setSrcDirs(listOf(project(":data").file("src/main/java/app/flickwallet/data/btc/electrum")))
    kotlin.include("ElectrumAddress.kt")
}
val transport by sourceSets.creating
kotlin.sourceSets.named("transport") {
    kotlin.setSrcDirs(listOf(project(":data").file("src/transport/kotlin")))
}
val assembly by sourceSets.creating
kotlin.sourceSets.named("assembly") {
    kotlin.setSrcDirs(listOf(project(":data").file("src/assembly/kotlin")))
}
val observation by sourceSets.creating
val input by sourceSets.creating
val handlers by sourceSets.creating
val installer by sourceSets.creating
for (role in listOf(handlers, installer)) {
    kotlin.sourceSets.named(role.name) {
        kotlin.setSrcDirs(listOf(project(":app").file("src/${role.name}/kotlin")))
    }
}
val due by sourceSets.creating
val jobs by sourceSets.creating
kotlin.sourceSets.named("jobs") {
    kotlin.setSrcDirs(listOf(project(":data").file("src/jobs/kotlin")))
}
val facts by sourceSets.creating
val time by sourceSets.creating
val values by sourceSets.creating
val protocol by sourceSets.creating
val testClock by sourceSets.creating
kotlin.sourceSets.named("protocol") {
    kotlin.setSrcDirs(listOf(project(":data").file("src/protocol/kotlin")))
}

val dispatchApi = tasks.register<Jar>("dispatchApiJar") {
    archiveClassifier.set("dispatch-api")
    from(sourceSets.main.get().output)
    include("**/Attempt.class", "**/Attempt\$Dispatch.class", "**/Attempt\$ProbeUnavailable.class",
        "**/DispatchReceiver.class")
}

val keyApi = tasks.register<Jar>("keyApiJar") {
    archiveClassifier.set("key-api")
    from(project(":core").tasks.matching { it.name == "compileDebugKotlin" })
    include("**/core/*.class", "META-INF/*.kotlin_module")
}

dependencies {
    add(handlers.implementationConfigurationName, input.output)
    add(installer.implementationConfigurationName, handlers.output)
    add(installer.implementationConfigurationName, input.output)
    add(jobs.compileOnlyConfigurationName, project(":data", configuration = "androidPlatform"))
    add(jobs.implementationConfigurationName, due.output)
    add(jobs.implementationConfigurationName, "org.jetbrains.kotlinx:kotlinx-coroutines-core:${libs.versions.coroutines.get()}")
    add(observation.implementationConfigurationName, "org.jetbrains.kotlinx:kotlinx-coroutines-core:${libs.versions.coroutines.get()}")
    add(proof.implementationConfigurationName, facts.output)
    add(transport.compileOnlyConfigurationName, addressPolicy.output)
    add(transport.compileOnlyConfigurationName, project(":data", configuration = "httpPlatform"))
    add(transport.implementationConfigurationName, time.output)
    add(transport.compileOnlyConfigurationName, files(dispatchApi))
    add(transport.implementationConfigurationName, "org.jetbrains.kotlinx:kotlinx-coroutines-core:${libs.versions.coroutines.get()}")
    add(assembly.compileOnlyConfigurationName, files(keyApi))
    add(assembly.implementationConfigurationName, time.output)
    add(assembly.implementationConfigurationName, "org.jetbrains.kotlinx:kotlinx-coroutines-core:${libs.versions.coroutines.get()}")
    add(assembly.implementationConfigurationName, proof.output)
    add(assembly.implementationConfigurationName, facts.output)
    add(assembly.implementationConfigurationName, sourceSets.main.get().output)
    add(assembly.compileOnlyConfigurationName, project(":data", configuration = "androidPlatform"))
    implementation(proof.output)
    implementation(observation.output)
    implementation(facts.output)
    implementation(time.output)
    implementation(values.output)
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:${libs.versions.coroutines.get()}")
    add(protocol.implementationConfigurationName, values.output)
    add(testClock.implementationConfigurationName, time.output)
    add(testClock.compileOnlyConfigurationName, transport.output)
    add(testClock.implementationConfigurationName, libs.kotlinx.coroutines.test)
    testImplementation(testClock.output)
    testImplementation(transport.output)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation("org.ow2.asm:asm:9.9.1")
    testImplementation(protocol.output)
}

for (role in listOf(proof, assembly, transport, observation, input, handlers, installer, due, jobs, facts, time, values, protocol, testClock)) {
    val isolated = configurations.create(role.name) {
        isCanBeConsumed = true
        isCanBeResolved = false
    }
    val bundle = tasks.register<Jar>("${role.name}Jar") {
        archiveClassifier.set(role.name)
        from(role.output)
        if (role == assembly) exclude("**/StoreApplication.class")
    }
    artifacts.add(isolated.name, bundle)
}

for (part in listOf("engineApi", "lifecycle", "platformApi", "leadView")) {
    val surface = configurations.create(part) {
        isCanBeConsumed = true
        isCanBeResolved = false
    }
    val archive = tasks.register<Jar>("${part}Jar") {
        archiveClassifier.set(part)
        if (part == "engineApi") {
            from(sourceSets.main.get().output)
            exclude("**/ReadFactory.class", "**/DispatchReceiver.class")
        } else if (part == "leadView") {
            from(sourceSets.main.get().output)
            include("**/LeadView.class", "**/LeadView\$Answer.class")
        } else if (part == "platformApi") {
            from(transport.output)
            include("**/rpc/Clock.class", "**/rpc/Clock\$*.class", "**/rpc/CleartextGuard*.class",
                "**/net/NetFailure*.class")
        } else {
            from(assembly.output)
            include("**/StoreApplication.class")
        }
    }
    artifacts.add(surface.name, archive)
}

configurations.matching { it.name.startsWith("kotlinCompilerPluginClasspath") }.configureEach {
    exclude(group = "org.jetbrains.kotlin", module = "kotlin-scripting-compiler-embeddable")
    exclude(group = "org.jetbrains.kotlin", module = "kotlin-scripting-compiler-impl-embeddable")
}

tasks.test {
    inputs.files(values.output.classesDirs, protocol.output.classesDirs).withPathSensitivity(PathSensitivity.RELATIVE)
    systemProperty("role.values", values.output.classesDirs.asPath)
    systemProperty("role.protocol", protocol.output.classesDirs.asPath)
}

tasks.test {
    for (role in listOf(sourceSets.main.get(), installer, handlers, input, due, jobs, time, observation, facts, assembly, proof, transport, addressPolicy)) {
        inputs.files(role.output.classesDirs).withPathSensitivity(PathSensitivity.RELATIVE)
        systemProperty("role.${role.name}", role.output.classesDirs.asPath)
    }
}

val noGlobalsMain = files(
    listOf(sourceSets.main.get(), proof, addressPolicy, transport, assembly, observation, input, handlers, installer, due, jobs, facts, time, values, protocol)
        .map { it.output.classesDirs },
    listOf(":app", ":data", ":core", ":ui").map { module ->
        project(module).tasks.matching { it.name == "compileDebugKotlin" || it.name == "compileDebugJavaWithJavac" }
    },
)
val noGlobalsKnown = files(project(":app").tasks.matching { it.name == "compileDebugUnitTestKotlin" })
tasks.register<Test>("verifyNoGlobals") {
    group = "verification"
    description = "Fails on a mutable global of main code with no line in gradle/globals.rules, and on a stale line."
    useJUnit()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter { includeTestsMatching("app.flickwallet.sync.NoGlobalsGateTest") }
    inputs.files(noGlobalsMain).withPropertyName("noGlobalsMain").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.files(noGlobalsKnown).withPropertyName("noGlobalsKnown").withPathSensitivity(PathSensitivity.RELATIVE)
    val mainDirs = noGlobalsMain
    val knownDirs = noGlobalsKnown
    jvmArgumentProviders.add(CommandLineArgumentProvider {
        listOf("-Dflick.noGlobals.main=${mainDirs.asPath}", "-Dflick.noGlobals.known=${knownDirs.asPath}")
    })
}
tasks.test {
    filter { excludeTestsMatching("app.flickwallet.sync.NoGlobalsGateTest") }
}
