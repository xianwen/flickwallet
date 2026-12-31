plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.android.test) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.test.retry) apply false
}

allprojects {
    pluginManager.apply("org.gradle.test-retry")
    tasks.withType<Test>().configureEach {
        extensions.configure<org.gradle.testretry.TestRetryTaskExtension>("retry") {
            maxRetries.set(2)
            maxFailures.set(10)
            failOnPassedAfterRetry.set(false)
            failOnSkippedAfterRetry.set(true)
        }
    }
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

val globalsRules = file("gradle/globals.rules")
allprojects {
    tasks.withType<Test>().configureEach {
        val reportDir = layout.buildDirectory.dir("reports/globals/$name").get().asFile
        inputs.file(globalsRules).withPropertyName("globalsRules").withPathSensitivity(PathSensitivity.NONE)
        systemProperty("flick.globalsRules", globalsRules.absolutePath)
        systemProperty("flick.globalsReportDir", reportDir.absolutePath)
        doFirst { reportDir.deleteRecursively() }
    }
}
tasks.register("verifyNoGlobals") {
    group = "verification"
    description = "Runs :sync-runtime:verifyNoGlobals, the gate on gradle/globals.rules."
    dependsOn(":sync-runtime:verifyNoGlobals")
}
project(":app").tasks.matching { it.name == "testDebugUnitTest" }.configureEach {
    dependsOn(":sync-runtime:verifyNoGlobals")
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
        jvmArgs("-Djava.net.preferIPv4Stack=true")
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

class TestTimeBan(private val projectPath: String) : Action<Task>, java.io.Serializable {
    private fun simple(owner: String) = owner.substringAfterLast('/').replace('$', '.')

    private fun banned(owner: String, name: String, desc: String, mask: Int?): String? {
        val timed = desc.substringBefore(')').let { "Ljava/util/concurrent/TimeUnit;" in it || "Ljava/time/Duration;" in it }
        return when {
            owner == "java/lang/System" && (name == "currentTimeMillis" || name == "nanoTime") -> "System.$name"
            owner.startsWith("java/time/") && name == "now" -> "${simple(owner)}.now"
            (owner == "java/time/Clock" || owner == "java/time/InstantSource") && name.startsWith("system") -> "${simple(owner)}.$name"
            owner == "java/util/Date" && name == "<init>" && desc == "()V" -> "Date()"
            owner == "java/util/Calendar" && name == "getInstance" -> "Calendar.getInstance"
            owner == "android/os/SystemClock" -> "SystemClock.$name"
            owner in REAL_CLOCKS -> simple(owner)
            owner == "java/lang/Thread" && name == "sleep" -> "Thread.sleep"
            owner == "java/util/concurrent/TimeUnit" && name == "sleep" -> "TimeUnit.sleep"
            owner == "java/util/concurrent/locks/LockSupport" && (name == "parkNanos" || name == "parkUntil") -> "LockSupport.$name"
            owner == "java/lang/Thread" && name == "join" && desc != "()V" -> "Thread.join with a timeout"
            name == "wait" && (desc == "(J)V" || desc == "(JI)V") -> "Object.wait with a timeout"
            timed && !owner.startsWith("java/time/") && owner != "java/util/concurrent/TimeUnit" && (owner.startsWith("java/") || owner.startsWith("javax/") || owner.startsWith("android/") ||
                (owner.startsWith("kotlinx/coroutines/") && !owner.startsWith("kotlinx/coroutines/test/")) ||
                (owner.startsWith("mockwebserver3/") || owner.startsWith("okhttp3/mockwebserver/")) && name == "takeRequest") -> "${simple(owner)}.$name with a timeout"
            owner == "kotlinx/coroutines/DelayKt" && name.startsWith("delay") -> "kotlinx.coroutines.delay"
            owner == "kotlinx/coroutines/TimeoutKt" && name.startsWith("withTimeout") -> "kotlinx.coroutines.${name.substringBefore('-')}"
            owner == "kotlinx/coroutines/test/TestBuildersKt" && name.startsWith("runTest") && runTestTimeout(name, desc, mask) -> "runTest with a timeout"
            owner.startsWith("androidx/compose/ui/test/") && name.startsWith("waitUntil") -> "Compose $name"
            else -> null
        }
    }

    private fun runTestTimeout(name: String, desc: String, mask: Int?): Boolean {
        if (!name.endsWith("\$default")) return true
        val bit = if (desc.startsWith("(Lkotlinx/coroutines/test/TestScope;")) 1 else 2
        return mask == null || mask and bit == 0
    }

    override fun execute(task: Task) {
        val bad = sortedSetOf<String>()
        task.outputs.files.asFileTree.matching { include("**/*.class") }.forEach { file ->
            val reader = org.objectweb.asm.ClassReader(file.readBytes())
            val caller = reader.className
            reader.accept(object : org.objectweb.asm.ClassVisitor(org.objectweb.asm.Opcodes.ASM9) {
                var source = ""
                override fun visitSource(file: String?, debug: String?) { source = file.orEmpty() }
                override fun visitMethod(access: Int, method: String, desc: String, signature: String?, exceptions: Array<out String>?) =
                    object : org.objectweb.asm.MethodVisitor(org.objectweb.asm.Opcodes.ASM9) {
                        var line = 0
                        var lastInt: Int? = null
                        var previousInt: Int? = null
                        fun push(value: Int?) { previousInt = lastInt; lastInt = value }
                        fun call(owner: String, name: String, descriptor: String, mask: Int? = null) {
                            val what = banned(owner, name, descriptor, mask) ?: return
                            bad += "$projectPath $source:$line ${caller.substringAfterLast('/')}.$method calls $what"
                        }
                        override fun visitLineNumber(number: Int, start: org.objectweb.asm.Label) { line = number }
                        override fun visitInsn(opcode: Int) =
                            push(if (opcode in org.objectweb.asm.Opcodes.ICONST_M1..org.objectweb.asm.Opcodes.ICONST_5) opcode - org.objectweb.asm.Opcodes.ICONST_0
                                else if (opcode == org.objectweb.asm.Opcodes.ACONST_NULL) lastInt else null)
                        override fun visitIntInsn(opcode: Int, operand: Int) = push(if (opcode == org.objectweb.asm.Opcodes.NEWARRAY) null else operand)
                        override fun visitLdcInsn(value: Any?) {
                            (value as? org.objectweb.asm.Handle)?.let { call(it.owner, it.name, it.desc) }
                            push(value as? Int)
                        }
                        override fun visitVarInsn(opcode: Int, varIndex: Int) = push(null)
                        override fun visitFieldInsn(opcode: Int, owner: String, name: String, descriptor: String) {
                            push(null)
                            if (owner in REAL_CLOCKS) call(owner, name, "()V")
                        }
                        override fun visitMethodInsn(opcode: Int, owner: String, name: String, descriptor: String, itf: Boolean) {
                            call(owner, name, descriptor, lastInt)
                            push(null)
                        }
                        override fun visitInvokeDynamicInsn(name: String, descriptor: String, bootstrap: org.objectweb.asm.Handle, vararg args: Any) {
                            args.filterIsInstance<org.objectweb.asm.Handle>().forEach { call(it.owner, it.name, it.desc) }
                            push(null)
                        }
                    }
            }, org.objectweb.asm.ClassReader.SKIP_FRAMES)
        }
        check(bad.isEmpty()) {
            "JVM tests run on virtual time (sync-runtime/src/testClock): read time from TestClock, use " +
                "app.flickwallet.testclock.delay/withTimeout/withTimeoutOrNull under runTest, and wait for real threads " +
                "with Handoff.kt (awaitOrFail, getOrFail, joinOrFail, awaitCondition, handoff).\n" + bad.joinToString("\n")
        }
    }

    companion object {
        val REAL_CLOCKS = setOf("kotlinx/datetime/Clock\$System", "kotlin/time/Clock\$System", "kotlin/time/TimeSource\$Monotonic",
            "kotlin/time/TimeSource\$Monotonic\$ValueTimeMark", "app/flickwallet/data/rpc/Clock\$System")
    }
}
allprojects {
    val jvmTestCompile = Regex("compile\\w*UnitTest(Kotlin|JavaWithJavac)|compileTest(Kotlin|Java)")
    val testCode = path == ":testsupport"
    tasks.matching { jvmTestCompile.matches(it.name) || (testCode && Regex("compile\\w*(Kotlin|JavaWithJavac)").matches(it.name)) }
        .configureEach { doLast(TestTimeBan(path)) }
}

class DeviceTestWaits(private val exempt: Set<String>) : Action<Task>, java.io.Serializable {
    private fun forbidden(owner: String, name: String): String? = when {
        owner == "java/lang/Thread" && name == "sleep" -> "Thread.sleep"
        owner == "android/os/SystemClock" && name == "sleep" -> "SystemClock.sleep"
        owner == "java/util/concurrent/TimeUnit" && name == "sleep" -> "TimeUnit.sleep"
        owner.startsWith("kotlinx/coroutines/BuildersKt") && name.startsWith("runBlocking") -> "runBlocking"
        owner.startsWith("androidx/compose/ui/test/") && (name.startsWith("waitUntil") || name == "waitForIdle" || name == "awaitIdle") -> "Compose $name"
        owner == "androidx/test/espresso/Espresso" && name == "onIdle" -> "Espresso.onIdle"
        owner == "android/app/Instrumentation" && name == "waitForIdleSync" -> "Instrumentation.waitForIdleSync"
        else -> null
    }

    override fun execute(task: Task) {
        val bad = sortedSetOf<String>()
        task.outputs.files.asFileTree.matching { include("**/*.class") }.forEach { file ->
            val reader = org.objectweb.asm.ClassReader(file.readBytes())
            val caller = reader.className
            if (caller.substringBeforeLast('/').endsWith("/harness")) return@forEach
            reader.accept(object : org.objectweb.asm.ClassVisitor(org.objectweb.asm.Opcodes.ASM9) {
                var source = ""
                override fun visitSource(file: String?, debug: String?) { source = file.orEmpty() }
                override fun visitMethod(access: Int, method: String, desc: String, signature: String?, exceptions: Array<out String>?) =
                    object : org.objectweb.asm.MethodVisitor(org.objectweb.asm.Opcodes.ASM9) {
                        fun call(owner: String, name: String) {
                            val what = forbidden(owner, name) ?: return
                            if (source !in exempt) bad += "$source: ${caller.substringAfterLast('/')}.$method calls $what"
                        }
                        override fun visitMethodInsn(opcode: Int, owner: String, name: String, descriptor: String, itf: Boolean) = call(owner, name)
                        override fun visitInvokeDynamicInsn(name: String, descriptor: String, bootstrap: org.objectweb.asm.Handle, vararg args: Any) =
                            args.filterIsInstance<org.objectweb.asm.Handle>().forEach { call(it.owner, it.name) }
                    }
            }, org.objectweb.asm.ClassReader.SKIP_FRAMES)
        }
        check(bad.isEmpty()) {
            "Device tests wait only through their module's harness (a `harness` package: waitFor, waitForNode, idle, pause, call).\n" +
                bad.joinToString("\n")
        }
    }
}
allprojects {
    val shots = providers.gradleProperty("flickReleaseShots").orNull == "true"
    val shotsSources = if (shots) fileTree("src/androidTestShots/java").files.map { it.name }.toSet() else emptySet()
    tasks.matching { it.name.matches(Regex("compile\\w*AndroidTest(Kotlin|JavaWithJavac)")) }.configureEach {
        doLast(DeviceTestWaits(shotsSources))
    }
}
