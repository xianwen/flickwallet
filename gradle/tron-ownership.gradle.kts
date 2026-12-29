import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.ConstantDynamic
import org.objectweb.asm.Handle
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes

buildscript {
    repositories { mavenCentral() }
    dependencies { classpath("org.ow2.asm:asm:9.9.1") }
}

class TronAccess(
    private val spec: File,
    private val probes: Boolean,
    private val combined: FileCollection? = null,
) : Action<Task>, java.io.Serializable {
    override fun execute(task: Task) {
        val authorized = mutableMapOf<String, MutableSet<String>>()
        for (line in spec.readLines()) {
            val rule = line.substringBefore('#').trim()
            if (rule.isEmpty()) continue
            val words = rule.split(' ').filter(String::isNotEmpty)
            for (sink in words.first().split(',')) {
                authorized.getOrPut(sink) { mutableSetOf() }.addAll(words.drop(1))
            }
        }
        val exact = authorized.keys.filter { it.startsWith("=") }.map { it.substringBefore('(') }.toSet()
        val violations = sortedSetOf<String>()
        val rejected = mutableSetOf<String>()
        val examples = mutableSetOf<String>()
        val observed = mutableSetOf<Pair<String, String>>()
        val classes = (combined ?: task.outputs.files).asFileTree.matching {
            include(if (probes) "**/TronForbiddenCalls*.class" else "**/*.class")
        }
        val inputs = classes.map { it.readBytes() } + if (probes) clockProbes() else emptyList()
        for (bytes in inputs) {
            val reader = ClassReader(bytes)
            val caller = name(reader.className)
            val outer = caller.substringBefore('$')
            reader.accept(object : ClassVisitor(Opcodes.ASM9) {
                override fun visitMethod(flags: Int, method: String, desc: String, signature: String?, exceptions: Array<out String>?): MethodVisitor {
                    val role = role(caller, method)
                    if (probes && role.startsWith("deny")) examples += role
                    return object : MethodVisitor(Opcodes.ASM9) {
                        fun checkCall(type: String, member: String, signature: String) {
                            val target = "=${name(type)}.$member"
                            if (target in exact) {
                                val source = "$caller.$method$desc"
                                if (combined != null) observed += (target + signature) to source
                                if (source !in authorized[target + signature].orEmpty()) {
                                    if (probes) rejected += role else violations += "$source -> $target$signature"
                                }
                                return
                            }
                            val owner = name(type).let { if (it == "data/rpc/Clock\$System") it else it.substringBefore('$') }
                            val entry = member.removePrefix("access\$").substringBefore('$').substringBefore('-')
                            val sink = "$owner.$entry"
                            val allowed = authorized[sink] ?: authorized["$owner.*"] ?: return
                            if (outer == owner || "$outer.$role" in allowed || "$outer.*" in allowed) return
                            if (probes) rejected += role else violations += "$caller.$method -> $sink"
                        }

                        override fun visitMethodInsn(opcode: Int, owner: String, name: String, descriptor: String, itf: Boolean) =
                            checkCall(owner, name, descriptor)

                        override fun visitInvokeDynamicInsn(name: String, descriptor: String, bootstrap: Handle, vararg args: Any) {
                            constant(bootstrap)
                            args.forEach(::constant)
                        }

                        override fun visitLdcInsn(value: Any) = constant(value)

                        private fun constant(value: Any?) {
                            when (value) {
                                is Handle -> checkCall(value.owner, value.name, value.desc)
                                is ConstantDynamic -> {
                                    constant(value.bootstrapMethod)
                                    repeat(value.bootstrapMethodArgumentCount) { constant(value.getBootstrapMethodArgument(it)) }
                                }
                            }
                        }
                    }
                }
            }, ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES)
        }
        if (combined != null) {
            val grants = authorized.filterKeys { it.startsWith("=") }
                .flatMap { (sink, sources) -> sources.map { sink to it } }.toSet()
            check(grants.isNotEmpty() && grants == observed) {
                "Unused or missing binary grants: ${grants - observed}. Unlisted calls: ${observed - grants}"
            }
        }
        if (probes) {
            val required = setOf(
                "denyAccount", "denyInjectedUptime", "denyAnchor", "denyClient", "denyClose",
                "denyCommit", "denyCommitOrder", "denyCompletion", "denyDelete",
                "denyDueAsInput", "denyError", "denyFee", "denyHandle",
                "denyIntent", "denyLease", "denyNestedReserve", "denyPage",
                "denyPlatform", "denyPredecessor", "denyRebinding", "denyReference",
                "denyPoll", "denySelect", "denyResume", "denyReconnect", "denyPass", "denyStop", "denyMailbox",
                "denyBatchRegistration", "denyBatchOwner", "denySchedule", "denyQueue",
                "denyDriver", "denyJobKey", "denyPageClaim", "denyImport",
                "denyBatchStop", "denyCheck", "denyHistoryRank", "denyPullRank",
                "denyLead", "denyDispatch",
                "denyBatchPeers", "denyPeerRead", "denyFixedPeer", "denyQuorum",
                "denyFanOut", "denyDebit", "denyBatchExchange", "denyIndexPage",
                "denyFrame", "denySetup", "denyFeed", "denyScan",
                "denyRecovery", "denyLogReader",
                "denyBalanceFinish", "denyBalanceOpen", "denyBalanceBegin", "denyBalanceApplied",
                "denyWindowAdvance", "denyWindowStart", "denyCursorUse", "denyCursorStore",
                "denyGapClose", "denyStageRelease", "denyHistoryInsert", "denyHistoryProgress",
                "denyRepairFee", "denyRepairSender", "denyFinality", "denyRewind",
                "denyRawDelete", "denyOwnInsert", "denyPendingClaim", "denyNoticeTake",
                "denyCredit", "denyCheckedAccept", "denyBootstrap", "denyPreload",
                "denyStoreAccess", "denyDisplayTarget",
                "denyIntentDispatch", "denyOwnedDispatch",
                "denyRegistration", "denyReinstall", "denyReserveWrapper", "denyRow",
                "denyProviderInstall", "denyRank", "denyProbe", "denyIssue",
                "denyPhysical", "denyExchange", "denyAlternateClient", "denySource",
                "denyReview", "denyCorrection", "denyApply", "denyWindow",
                "denyProof", "denyPart", "denyReservation", "denyCursor",
                "denyProgress", "denyPageWrite", "denyExpiry", "denyReviewWrite", "denyConsume", "denyDelivery",
                "denySigner", "denySql", "denyStatus", "denyUptime",
            )
            check(examples == required) { "Changed boundary probes in ${task.path}: missing ${required - examples}, new ${examples - required}" }
            check(rejected.containsAll(examples)) {
                "Missing Tron boundary detections in ${task.path}: ${examples - rejected}"
            }
        } else check(violations.isEmpty()) {
            "Calls outside the Tron operation owner in ${task.path}:\n" + violations.joinToString("\n")
        }
    }

    private fun name(type: String) = type.removePrefix("app/flickwallet/")

    private fun clockProbes(): List<ByteArray> = listOf(
        ClassWriter(ClassWriter.COMPUTE_MAXS).apply {
            visit(Opcodes.V17, Opcodes.ACC_FINAL, "app/flickwallet/data/TronForbiddenCalls\$Clock", null, "java/lang/Object", null)
            fun probe(method: String, desc: String, call: MethodVisitor.() -> Unit) =
                visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, method, desc, null, null).apply {
                    visitCode()
                    call()
                    visitInsn(Opcodes.LRETURN)
                    visitMaxs(0, 0)
                    visitEnd()
                }
            probe("denyPlatform", "()J") { visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/System", "nanoTime", "()J", false) }
            probe("denyUptime", "(Lapp/flickwallet/data/rpc/Clock\$System;)J") {
                visitVarInsn(Opcodes.ALOAD, 0)
                visitMethodInsn(Opcodes.INVOKEVIRTUAL, "app/flickwallet/data/rpc/Clock\$System", "monoMs", "()J", false)
            }
            visitEnd()
        }.toByteArray(),
    )

    private fun role(type: String, method: String): String {
        val base = method.removePrefix("access\$").substringBefore('$').substringBefore('-')
        if (base in setOf("invokeSuspend", "invoke", "create", "emit", "get", "<init>") && '$' in type) {
            type.split('$').drop(1).firstOrNull { it.firstOrNull()?.isLowerCase() == true }?.let { return it }
        }
        return base
    }
}

val rules = file("gradle/tron-ownership.rules")
subprojects {
    if (name in setOf("app", "data", "ui", "core", "sync-runtime")) {
        val dataModule = name == "data"
        tasks.configureEach {
            val probes = dataModule && name == "compileDebugUnitTestKotlin"
            if (probes || (name.matches(Regex("compile.*(Kotlin|JavaWithJavac|Java)")) && !name.contains("Test"))) {
                inputs.file(rules).withPathSensitivity(PathSensitivity.RELATIVE)
                doLast(TronAccess(rules, probes))
            }
        }
    }
}

val ownerBinaries = files()
for (module in listOf(":app", ":data", ":sync-runtime", ":core", ":ui")) {
    val compilers = project(module).tasks.matching {
        if (module == ":sync-runtime") it.name.matches(Regex("compile.*(Kotlin|Java)")) && !it.name.contains("Test")
        else it.name == "compileDebugKotlin" || it.name == "compileDebugJavaWithJavac"
    }
    ownerBinaries.from(compilers)
}
val verifyReadGrants = tasks.register("verifyReadGrants") {
    inputs.files(ownerBinaries).withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.file(rules).withPathSensitivity(PathSensitivity.RELATIVE)
    doLast(TronAccess(rules, false, ownerBinaries))
}
project(":app").tasks.matching { it.name == "testDebugUnitTest" }.configureEach {
    dependsOn(verifyReadGrants)
}
