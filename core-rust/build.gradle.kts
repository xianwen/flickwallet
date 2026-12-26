import org.gradle.process.ExecOperations
import javax.inject.Inject

plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "app.flickwallet.core.rust"
    compileSdk = 37
    compileSdkMinor = 2

    defaultConfig {
        minSdk = 31
        consumerProguardFiles("consumer-rules.pro")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(libs.jna) { artifact { type = "aar" } }
}

abstract class CargoTask : DefaultTask() {
    @get:Inject abstract val execOps: ExecOperations

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val rustSources: ConfigurableFileCollection

    @get:Internal abstract val crateDir: DirectoryProperty
    @get:Input abstract val cargo: Property<String>

    protected fun cargo(vararg args: String, env: Map<String, String> = emptyMap()) {
        execOps.exec {
            workingDir = crateDir.get().asFile
            environment(env)
            commandLine(cargo.get(), *args)
        }
    }
}

abstract class CargoNdkBuild : CargoTask() {
    @get:Input abstract val abis: ListProperty<String>
    @get:Input abstract val platform: Property<Int>
    @get:Input abstract val ndkVersion: Property<String>
    @get:Internal abstract val sdkDir: DirectoryProperty
    @get:Internal abstract val cargoHome: Property<String>
    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    @TaskAction
    fun build() {
        val ndk = sdkDir.get().asFile.resolve("ndk/${ndkVersion.get()}")
        check(ndk.resolve("source.properties").isFile) {
            "NDK ${ndkVersion.get()} is not installed at $ndk (D520: the Rust core is built with the " +
                "toolchain image's NDK). Install it: sdkmanager \"ndk;${ndkVersion.get()}\""
        }
        for (name in listOf("RUSTFLAGS", "CARGO_ENCODED_RUSTFLAGS")) {
            check(System.getenv(name).isNullOrEmpty()) { "$name is set; unset it (D520: it would drop the path remap)" }
        }
        val triples = mapOf("arm64-v8a" to "AARCH64_LINUX_ANDROID", "x86_64" to "X86_64_LINUX_ANDROID")
        val home = File(cargoHome.get()).absolutePath
        val remap = "--remap-path-prefix=$home=/cargo"
        val env = mapOf("ANDROID_NDK_HOME" to ndk.absolutePath) +
            abis.get().associate { abi ->
                val triple = triples[abi] ?: error("no Rust target mapped for ABI $abi")
                "CARGO_TARGET_${triple}_RUSTFLAGS" to remap
            }
        val out = outputDir.get().asFile
        out.deleteRecursively()
        val targets = abis.get().flatMap { listOf("-t", it) }.toTypedArray()
        cargo("ndk", *targets, "--platform", platform.get().toString(), "-o", out.absolutePath,
            "build", "--release", "--locked", env = env)
        val libs = out.walkTopDown().filter { it.name == "libflick_core.so" }.toList()
        check(libs.size == abis.get().size) { "cargo-ndk produced $libs" }
        libs.forEach { lib ->
            val needle = "$home/".toByteArray()
            val bytes = lib.readBytes()
            val leaked = (0..bytes.size - needle.size).any { i -> needle.indices.all { bytes[i + it] == needle[it] } }
            check(!leaked) { "$lib still contains $home; the path remap did not apply" }
            logger.lifecycle("Rust core ${lib.parentFile.name}: ${lib.length()} bytes")
        }
    }
}

abstract class UniffiBindgen : CargoTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val bindgenScript: RegularFileProperty
    @get:OutputDirectory abstract val kotlinDir: DirectoryProperty
    @get:OutputDirectory abstract val hostLibDir: DirectoryProperty

    @TaskAction
    fun generate() {
        val crate = crateDir.get().asFile
        val os = System.getProperty("os.name").lowercase()
        val libName = when {
            "mac" in os -> "libflick_core.dylib"
            "windows" in os -> "flick_core.dll"
            else -> "libflick_core.so"
        }
        cargo("build", "--lib", "--locked")
        val hostLib = crate.resolve("target/debug/$libName")
        val kotlinOut = kotlinDir.get().asFile.apply { deleteRecursively(); mkdirs() }
        execOps.exec {
            workingDir = crate
            environment("CARGO", cargo.get())
            commandLine("bash", bindgenScript.get().asFile.absolutePath,
                "generate", "--library", hostLib.absolutePath, "--language", "kotlin",
                "--out-dir", kotlinOut.absolutePath, "--no-format")
        }
        val hostOut = hostLibDir.get().asFile.apply { deleteRecursively(); mkdirs() }
        hostLib.copyTo(hostOut.resolve(libName))
    }
}

val crate = rootProject.layout.projectDirectory.dir("rust/core")
val cargoBinary: Provider<String> = providers.environmentVariable("CARGO").orElse(
    providers.systemProperty("user.home").map { home ->
        val rustup = File(home, ".cargo/bin/cargo")
        if (rustup.canExecute()) rustup.absolutePath else "cargo"
    },
)
val rustInputs = files(
    crate.dir("src"), crate.file("Cargo.toml"), crate.file("Cargo.lock"), crate.file("uniffi.toml"),
    crate.file("uniffi-bindgen.rs"), rootProject.layout.projectDirectory.file("rust-toolchain.toml"),
)

val flickNdkVersion = "27.3.13750724"

val cargoNdkBuild = tasks.register<CargoNdkBuild>("cargoNdkBuild") {
    crateDir.set(crate)
    rustSources.from(rustInputs)
    cargo.set(cargoBinary)
    abis.set(listOf("arm64-v8a"))
    platform.set(31)
    ndkVersion.set(flickNdkVersion)
    cargoHome.set(providers.environmentVariable("CARGO_HOME").orElse(
        providers.systemProperty("user.home").map { "$it/.cargo" }))
    sdkDir.set(androidComponents.sdkComponents.sdkDirectory)
    outputDir.set(layout.buildDirectory.dir("rust/jniLibs"))
}

val uniffiBindings = tasks.register<UniffiBindgen>("uniffiBindings") {
    crateDir.set(crate)
    rustSources.from(rustInputs)
    cargo.set(cargoBinary)
    bindgenScript.set(layout.projectDirectory.file("uniffi-bindgen.sh"))
    kotlinDir.set(layout.buildDirectory.dir("generated/uniffi/kotlin"))
    hostLibDir.set(layout.buildDirectory.dir("rust/host"))
}

androidComponents {
    onVariants { variant ->
        checkNotNull(variant.sources.jniLibs).addGeneratedSourceDirectory(cargoNdkBuild, CargoNdkBuild::outputDir)
        checkNotNull(variant.sources.kotlin).addGeneratedSourceDirectory(uniffiBindings, UniffiBindgen::kotlinDir)
    }
}
