package app.flickwallet.data.snapshot

import app.flickwallet.data.model.AssetId
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File

data class UiSnapshot(
    val total: String,
    val checked: String,
    val assets: List<AssetLine>,
    val totalLabel: String = "Total",
    val name: String = "",
    val address: String = "",
    val checkedMs: Long = 0L,
    val nameN: Int = -1,
) {
    data class AssetLine(val name: String, val amount: String, val usd: String, val inFlight: String, val asset: AssetId? = null, val underOneUntilMs: Long = 0L) {
        fun underOneAt(nowMs: Long): Boolean = nowMs <= underOneUntilMs
    }

    fun encode(): ByteArray = ByteArrayOutputStream(512).also { bytes ->
        DataOutputStream(bytes).use { out ->
            out.writeByte(VERSION)
            out.writeUTF(total)
            out.writeUTF(totalLabel)
            out.writeUTF(name)
            out.writeUTF(address)
            out.writeUTF("")
            out.writeUTF("")
            out.writeByte(assets.size)
            assets.forEach {
                out.writeUTF(it.name)
                out.writeUTF(it.amount)
                out.writeUTF(it.usd)
                out.writeUTF(it.inFlight)
                out.writeUTF(it.asset?.name ?: "")
                out.writeLong(it.underOneUntilMs)
            }
            out.writeLong(checkedMs)
            out.writeInt(nameN)
        }
    }.toByteArray()

    companion object {
        const val VERSION = 8

        private const val V7 = 7

        private const val V6 = 6

        private const val V047 = 5

        fun legacyAsset(name: String): AssetId? = when (name) {
            "Ether" -> AssetId.ETH
            "Bitcoin" -> AssetId.BTC
            else -> AssetId.stored(name)
        }

        fun decode(bytes: ByteArray): UiSnapshot? = runCatching {
            DataInputStream(ByteArrayInputStream(bytes)).use { input ->
                val version = input.readUnsignedByte()
                if (version != VERSION && version != V7 && version != V6 && version != V047) return null
                val total = input.readUTF()
                val totalLabel = input.readUTF().let { if (it.startsWith("Total")) "Total" else it }
                val name = input.readUTF()
                val address = input.readUTF()
                input.readUTF()
                input.readUTF()
                val checked = ""
                val n = input.readUnsignedByte()
                val assets = List(n) {
                    val line = AssetLine(input.readUTF(), input.readUTF(), input.readUTF(), input.readUTF())
                    val id = if (version == V047) "" else input.readUTF()
                    val withId = line.copy(asset = if (version == V047) legacyAsset(line.name) else AssetId.stored(id))
                    (if (version >= V7) withId.copy(underOneUntilMs = input.readLong()) else withId).takeIf { id.isEmpty() || it.asset != null }
                }.filterNotNull()
                val checkedMs = input.readLong()
                val nameN = if (version == VERSION) input.readInt().takeIf { it > 0 } ?: -1 else -1
                UiSnapshot(total, checked, assets, totalLabel, name, address, checkedMs, nameN)
            }
        }.getOrNull()
    }
}

class SnapshotFile(dir: File, walletId: Long = 1) {
    private val file = File(dir, if (walletId == 1L) "ui_snapshot.bin" else "ui_snapshot_w$walletId.bin")

    fun read(): UiSnapshot? =
        if (file.exists()) runCatching { UiSnapshot.decode(android.util.AtomicFile(file).readFully()) }.getOrNull() else null

    @Synchronized
    fun write(snapshot: UiSnapshot) {
        val atomic = android.util.AtomicFile(file)
        val out = atomic.startWrite()
        try {
            out.write(snapshot.encode())
            atomic.finishWrite(out)
        } catch (e: java.io.IOException) {
            atomic.failWrite(out)
            throw e
        }
    }

    fun delete() {
        android.util.AtomicFile(file).delete()
    }
}
