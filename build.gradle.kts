plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.android.test) apply false
    alias(libs.plugins.kotlin.compose) apply false
}

allprojects {
    tasks.register("resolveCiDependencies") {
        val proj = project
        notCompatibleWithConfigurationCache("resolves this project's configurations")
        doLast {
            proj.configurations.filter { it.isCanBeResolved }.forEach { c ->
                runCatching { c.resolve() }.onFailure { proj.logger.info("skipped ${proj.path}:${c.name}: ${it.message}") }
            }
        }
    }
}

allprojects {
    tasks.withType<Test>().configureEach {
        outputs.cacheIf("tests always run") { false }
        outputs.upToDateWhen { false }
    }
}

abstract class TestWatchdog : BuildService<BuildServiceParameters.None>, AutoCloseable {
    private val timer = java.util.Timer("flick-test-watchdog", true)
    private val armed = java.util.concurrent.ConcurrentHashMap<String, java.util.TimerTask>()

    fun arm(taskPath: String, dumpAfterMs: Long, dumpDir: File) {
        val job = object : java.util.TimerTask() {
            override fun run() {
                runCatching { dump(taskPath, dumpDir) }.onFailure {
                    Logging.getLogger(TestWatchdog::class.java).lifecycle("Test watchdog: no thread dump for $taskPath: $it")
                }
            }
        }
        armed.put(taskPath, job)?.cancel()
        timer.schedule(job, dumpAfterMs)
    }

    fun disarm(taskPath: String) {
        armed.remove(taskPath)?.cancel()
    }

    override fun close() = timer.cancel()

    private fun dump(taskPath: String, dumpDir: File) {
        val log = Logging.getLogger(TestWatchdog::class.java)
        val marker = "-Dflick.testTask=$taskPath"
        val workers = ProcessHandle.current().descendants().filter { p ->
            val info = p.info()
            info.arguments().map { marker in it }.orElse(false) ||
                info.commandLine().map { it.contains(marker) }.orElse(false)
        }.toList()
        if (workers.isEmpty()) return
        log.lifecycle("Test watchdog: $taskPath is near its time limit; thread dump of ${workers.size} test JVM(s)")
        dumpDir.mkdirs()
        for (p in workers) {
            val bin = p.info().command().map { File(it).parentFile }.orElse(null)
            val jcmd = bin?.resolve("jcmd")?.takeIf { it.canExecute() }?.path ?: "jcmd"
            val file = dumpDir.resolve("thread-dump-${p.pid()}.txt")
            val text = runCatching {
                val proc = ProcessBuilder(jcmd, p.pid().toString(), "Thread.print", "-l")
                    .redirectErrorStream(true).redirectOutput(file).start()
                if (!proc.waitFor(60, java.util.concurrent.TimeUnit.SECONDS)) proc.destroyForcibly()
                file.readText()
            }.getOrElse { "jcmd failed: $it" }
            log.lifecycle("===== Test watchdog thread dump: $taskPath, test JVM pid ${p.pid()} =====\n$text\n===== end of thread dump, pid ${p.pid()} =====")
        }
    }
}

val testWatchdog = gradle.sharedServices.registerIfAbsent("flickTestWatchdog", TestWatchdog::class) {}
val testLimitSeconds = providers.gradleProperty("flick.testTimeoutSeconds").map { it.toLong() }.getOrElse(900L)
allprojects {
    tasks.withType<Test>().configureEach {
        val watchdog = testWatchdog
        val taskPath = path
        val dumpDir = reports.junitXml.outputLocation
        val dumpAfterMs = (testLimitSeconds - minOf(60L, testLimitSeconds / 2)) * 1000
        timeout.set(java.time.Duration.ofSeconds(testLimitSeconds))
        usesService(watchdog)
        jvmArgs("-Dflick.testTask=$taskPath")
        doFirst { watchdog.get().arm(taskPath, dumpAfterMs, dumpDir.get().asFile) }
        doLast { watchdog.get().disarm(taskPath) }
    }
}

allprojects {
    if (path == ":core-rust") return@allprojects
    tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinJvmCompile>().configureEach {
        compilerOptions.suppressWarnings.set(false)
        doFirst {
            val task = this as org.jetbrains.kotlin.gradle.tasks.KotlinJvmCompile
            val hiding = task.compilerOptions.freeCompilerArgs.get().filter { arg ->
                arg == "-nowarn" || arg.startsWith("-Xsuppress-warning") ||
                    (arg.startsWith("-Xwarning-level") && ":disabled" in arg)
            }
            check(hiding.isEmpty()) { "${task.path} hides Kotlin diagnostics with $hiding" }
            check(!task.compilerOptions.suppressWarnings.get()) { "${task.path} must keep suppressWarnings off" }
        }
    }
}

apply(from = "gradle/tron-ownership.gradle.kts")
