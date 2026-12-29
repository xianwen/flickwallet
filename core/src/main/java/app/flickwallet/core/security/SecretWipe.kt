package app.flickwallet.core.security

import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom

class SecretWipe(
    private val dir: File,
    private val aliases: AliasOps,
    private val io: DurableIo = DurableIo.Default,
    private val log: (String) -> Unit = {},
    private val newKey: () -> String = ::randomKey,
) {
    interface AliasOps {
        fun created(alias: String): Long?

        fun delete(alias: String)

        fun list(): List<String>
    }

    sealed interface Owner {
        data class Vault(val vaultId: Long, val accountId: Long) : Owner

        data class Wallet(val id: Long) : Owner

        data class Store(val token: String) : Owner
    }

    sealed interface Item {
        val name: String

        data class File(override val name: String, val sha256: String?) : Item

        data class Alias(override val name: String, val created: Long?, val needs: List<File>) : Item
    }

    data class Entry(
        val key: String,
        val owner: Owner,
        val items: List<Item>,
        val committed: Boolean,
        val attempts: Int = 0,
        val lastCause: String? = null,
    )

    data class Pending(val entries: List<Entry>, val unreadable: Int)

    class Unreadable(name: String, cause: Throwable?) : IOException("wipe record not readable: $name", cause)

    private val inFlight = HashSet<String>()

    fun fileItem(name: String): Item.File = Item.File(checkName(name), io.read(File(dir, name))?.let(::sha256))

    fun aliasItem(name: String): Item.Alias =
        Item.Alias(checkName(name), aliases.created(name), needsOf(name).map(::fileItem))

    fun seedItems(vaultId: Long): List<Item> {
        val v1 = KeyVault.fileFor(dir, vaultId).name
        val v2 = "${PinVault.SEED_PREFIX}$vaultId.bin"
        val testAlias = if (vaultId == 1L) "flick_seed_test" else "flick_seed_test_w$vaultId"
        return listOf(v1, "$v1.tmp", v2, "$v2.tmp").map(::fileItem) + aliasItem(KeyVault.aliasFor(vaultId)) + aliasItem(testAlias)
    }

    fun everything(ownServers: Boolean): List<Item> {
        val skip = if (ownServers) emptyList() else OWN_SERVER_NAMES
        val files = (dir.listFiles()?.map { it.name } ?: emptyList())
            .filter { n -> FILE_PREFIXES.any { n.startsWith(it) } && !n.startsWith(RECORD_PREFIX) && skip.none { n.startsWith(it) } }
        val keystore = runCatching { aliases.list() }.getOrElse { e ->
            log("wipe: Keystore aliases not listed (${e.javaClass.simpleName})")
            emptyList()
        }
        val names = (keystore.filter { a -> ALIAS_PREFIXES.any { a.startsWith(it) } } + FIXED_ALIASES).distinct().filter { a -> skip.none { a.startsWith(it) } }
        return files.sorted().map(::fileItem) + names.sorted().map(::aliasItem)
    }

    @Synchronized
    fun record(owner: Owner, items: List<Item>): Entry? {
        val entry = Entry(newKey(), owner, items, committed = false)
        return try {
            write(entry)
            inFlight += entry.key
            entry
        } catch (e: IOException) {
            log("wipe: record not written (${e.javaClass.simpleName})")
            null
        } catch (e: RuntimeException) {
            log("wipe: record not written (${e.javaClass.simpleName})")
            null
        }
    }

    @Synchronized
    fun markCommitted(entry: Entry): Entry {
        val done = entry.copy(committed = true)
        try {
            write(done)
        } catch (e: IOException) {
            log("wipe: committed mark not written (${e.javaClass.simpleName})")
        } catch (e: RuntimeException) {
            log("wipe: committed mark not written (${e.javaClass.simpleName})")
        }
        return done
    }

    @Synchronized
    fun drop(entry: Entry) {
        inFlight -= entry.key
        try {
            io.delete(recordFile(entry.key))
        } catch (e: IOException) {
            log("wipe: record not dropped (${e.javaClass.simpleName})")
        }
    }

    @Synchronized
    fun release(entry: Entry) {
        inFlight -= entry.key
    }

    @Synchronized
    fun finish(entry: Entry, aliasesToo: Boolean): Entry? {
        require(entry.committed) { "finish needs a confirmed commit" }
        inFlight -= entry.key
        val left = ArrayList<Item>()
        var cause: String? = null
        for (item in entry.items.sortedBy { if (it is Item.File) 0 else 1 }) {
            if (item is Item.Alias && !aliasesToo) {
                left += item
                continue
            }
            try {
                attempt(item)
            } catch (e: Exception) {
                left += item
                cause = e.javaClass.simpleName
                log("wipe: ${kind(item)} not deleted ($cause)")
            }
        }
        if (left.isEmpty()) {
            try {
                io.delete(recordFile(entry.key))
            } catch (e: IOException) {
                log("wipe: finished record not removed (${e.javaClass.simpleName})")
            }
            return null
        }
        val rest = entry.copy(items = left, attempts = entry.attempts + 1, lastCause = cause ?: entry.lastCause)
        try {
            write(rest)
        } catch (e: IOException) {
            log("wipe: record not updated (${e.javaClass.simpleName})")
        }
        return rest
    }

    @Synchronized
    fun pending(): Pending {
        val files = try {
            dir.listFiles()?.filter { it.name.startsWith(RECORD_PREFIX) } ?: emptyList()
        } catch (e: SecurityException) {
            log("wipe: records not listed (${e.javaClass.simpleName})")
            return Pending(emptyList(), 0)
        }
        val entries = ArrayList<Entry>()
        var unreadable = 0
        for (f in files) {
            if (f.name.endsWith(TMP_SUFFIX)) {
                try {
                    io.delete(f)
                } catch (e: IOException) {
                    log("wipe: stale record temp not removed (${e.javaClass.simpleName})")
                }
                continue
            }
            if (!f.name.endsWith(RECORD_SUFFIX)) continue
            val entry = try {
                readEntry(f)
            } catch (e: Exception) {
                unreadable++
                null
            } ?: continue
            if (entry.key !in inFlight) entries += entry
        }
        if (unreadable > 0) log("wipe: $unreadable record(s) not readable")
        return Pending(entries, unreadable)
    }

    fun hidden(): Set<String> = hiddenIn(dir, io)

    fun hides(name: String): Boolean =
        try {
            name in hidden()
        } catch (e: Exception) {
            log("wipe: hidden files not read (${e.javaClass.simpleName})")
            false
        }

    fun view(): View = View(dir, hidden())

    class View internal constructor(private val dir: File, private val hidden: Set<String>) {
        fun v1Ids(): List<Long> = KeyVault.v1Ids(dir).filter { KeyVault.fileFor(dir, it).name !in hidden }

        fun seedIds(): List<Long> = PinVault.seedIds(dir).filter { "${PinVault.SEED_PREFIX}$it.bin" !in hidden }

        fun hasPin(): Boolean = PinVault.hasPin(dir) && PinVault.PIN_FILE !in hidden

        fun storedIds(): List<Long> = (v1Ids() + if (hasPin()) seedIds() else emptyList()).distinct().sorted()

        fun exists(walletId: Long): Boolean =
            walletId in v1Ids() || (hasPin() && walletId in seedIds())
    }

    private fun attempt(item: Item) {
        when (item) {
            is Item.File -> {
                val f = File(dir, item.name)
                val bytes = io.read(f) ?: return
                if (item.sha256 == null || sha256(bytes) != item.sha256) return
                io.delete(f)
            }
            is Item.Alias -> {
                val now = aliases.created(item.name) ?: return
                if (item.created != now) return
                if (item.needs.any { n -> io.read(File(dir, n.name))?.let { b -> n.sha256 == null || sha256(b) != n.sha256 } == true }) return
                aliases.delete(item.name)
            }
        }
    }

    private fun recordFile(key: String) = File(dir, "$RECORD_PREFIX$key$RECORD_SUFFIX")

    private fun write(entry: Entry) = io.write(recordFile(entry.key), encode(entry).toByteArray(Charsets.UTF_8))

    private fun readEntry(f: File): Entry? {
        val bytes = io.read(f) ?: return null
        val key = f.name.removePrefix(RECORD_PREFIX).removeSuffix(RECORD_SUFFIX)
        return decode(key, String(bytes, Charsets.UTF_8))
    }

    companion object {
        const val RECORD_PREFIX = "flick_wipe_v1_"
        const val RECORD_SUFFIX = ".rec"
        private const val TMP_SUFFIX = ".tmp"
        private const val HEADER = "flick-wipe 1"

        private val FILE_PREFIXES = listOf("flick_seed_v1", PinVault.SEED_PREFIX, "flick_pin_", "flick_fp_v2", "flick_window_v2", EndpointSecrets.FILE.removeSuffix(".bin"), EndpointSecrets.BTC_SERVER_FILE.removeSuffix(".bin"))

        private val ALIAS_PREFIXES = listOf(KeyVault.SEED_ALIAS, "flick_seed_test")

        private val OWN_SERVER_NAMES = listOf(EndpointSecrets.ALIAS, EndpointSecrets.BTC_SERVER_ALIAS)

        private val FIXED_ALIASES = listOf(KeystoreDeviceKey.ALIAS, KeystoreFingerprintKey.ALIAS, KeystoreWindowKey.ALIAS, EndpointSecrets.ALIAS, EndpointSecrets.BTC_SERVER_ALIAS)

        fun needsOf(alias: String): List<String> = when {
            alias == KeystoreDeviceKey.ALIAS -> listOf(PinVault.PIN_FILE)
            alias == KeystoreFingerprintKey.ALIAS -> listOf(FingerprintWrap.FILE)
            alias == KeystoreWindowKey.ALIAS -> listOf(WindowWrap.FILE)
            alias == EndpointSecrets.ALIAS -> listOf(EndpointSecrets.FILE)
            alias == EndpointSecrets.BTC_SERVER_ALIAS -> listOf(EndpointSecrets.BTC_SERVER_FILE)
            alias == KeyVault.SEED_ALIAS || alias == "flick_seed_test" -> listOf("flick_seed_v1.bin")
            alias.startsWith("${KeyVault.SEED_ALIAS}_w") -> listOf("flick_seed_v1_w${alias.removePrefix("${KeyVault.SEED_ALIAS}_w")}.bin")
            alias.startsWith("flick_seed_test_w") -> listOf("flick_seed_v1_w${alias.removePrefix("flick_seed_test_w")}.bin")
            else -> emptyList()
        }

        fun hasStored(dir: File, active: Long): Boolean =
            try {
                val view = View(dir, hiddenIn(dir))
                view.exists(active) || view.storedIds().isNotEmpty()
            } catch (_: Unreadable) {
                KeyVault.exists(dir, active) || KeyVault.storedIds(dir).isNotEmpty()
            }

        fun hiddenIn(dir: File, io: DurableIo = DurableIo.Default): Set<String> {
            val out = HashSet<String>()
            val files = dir.listFiles()?.filter { it.name.startsWith(RECORD_PREFIX) && it.name.endsWith(RECORD_SUFFIX) } ?: return out
            for (f in files) {
                val entry = try {
                    val bytes = io.read(f) ?: continue
                    decode(f.name.removePrefix(RECORD_PREFIX).removeSuffix(RECORD_SUFFIX), String(bytes, Charsets.UTF_8))
                } catch (e: Exception) {
                    throw Unreadable(f.name, e)
                }
                if (!entry.committed) continue
                for (item in entry.items) {
                    if (item !is Item.File || item.sha256 == null) continue
                    val now = io.read(File(dir, item.name)) ?: continue
                    if (sha256(now) == item.sha256) out += item.name
                }
            }
            return out
        }

        internal fun sha256(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

        private fun randomKey(): String = ByteArray(8).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }

        private fun checkName(name: String): String {
            require(name.isNotEmpty() && name.none { it.isWhitespace() || it == '=' || it == ',' }) { "bad secret name" }
            return name
        }

        private fun kind(item: Item): String = when (item) {
            is Item.File -> "file"
            is Item.Alias -> "key"
        }

        internal fun encode(e: Entry): String = buildString {
            appendLine(HEADER)
            appendLine(
                when (val o = e.owner) {
                    is Owner.Vault -> "owner vault ${o.vaultId} ${o.accountId}"
                    is Owner.Wallet -> "owner wallet ${o.id}"
                    is Owner.Store -> "owner store ${o.token}"
                },
            )
            appendLine("committed ${if (e.committed) 1 else 0}")
            appendLine("attempts ${e.attempts}")
            appendLine("cause ${e.lastCause ?: "-"}")
            for (item in e.items) {
                when (item) {
                    is Item.File -> appendLine("file ${item.name} ${item.sha256 ?: "-"}")
                    is Item.Alias -> appendLine("alias ${item.name} ${item.created ?: "-"} ${item.needs.joinToString(",") { "${it.name}=${it.sha256 ?: "-"}" }.ifEmpty { "-" }}")
                }
            }
        }

        internal fun decode(key: String, text: String): Entry {
            val lines = text.lines().filter { it.isNotEmpty() }
            require(lines.firstOrNull() == HEADER) { "not a wipe record" }
            var owner: Owner? = null
            var committed: Boolean? = null
            var attempts = 0
            var cause: String? = null
            val items = ArrayList<Item>()
            for (line in lines.drop(1)) {
                val p = line.split(' ')
                when (p[0]) {
                    "owner" -> owner = when (p[1]) {
                        "vault" -> Owner.Vault(p[2].toLong(), p[3].toLong())
                        "wallet" -> Owner.Wallet(p[2].toLong())
                        "store" -> Owner.Store(p[2])
                        else -> throw IllegalArgumentException("owner")
                    }
                    "committed" -> committed = when (p[1]) {
                        "1" -> true
                        "0" -> false
                        else -> throw IllegalArgumentException("committed")
                    }
                    "attempts" -> attempts = p[1].toInt()
                    "cause" -> cause = p[1].takeIf { it != "-" }
                    "file" -> items += Item.File(p[1], p[2].takeIf { it != "-" })
                    "alias" -> items += Item.Alias(
                        p[1],
                        p[2].takeIf { it != "-" }?.toLong(),
                        if (p[3] == "-") emptyList() else p[3].split(',').map { n -> n.split('=').let { Item.File(it[0], it[1].takeIf { h -> h != "-" }) } },
                    )
                    else -> throw IllegalArgumentException("line")
                }
            }
            return Entry(key, requireNotNull(owner), items, requireNotNull(committed), attempts, cause)
        }
    }
}

class KeystoreAliases : SecretWipe.AliasOps {
    private val keyStore by lazy { java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) } }

    override fun created(alias: String): Long? = if (keyStore.containsAlias(alias)) keyStore.getCreationDate(alias)?.time ?: 0L else null

    override fun delete(alias: String) {
        if (keyStore.containsAlias(alias)) keyStore.deleteEntry(alias)
    }

    override fun list(): List<String> = keyStore.aliases().toList()
}
