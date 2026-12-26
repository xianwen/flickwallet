package app.flickwallet.core.security

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption

interface DurableIo {
    fun read(file: File): ByteArray?

    fun write(file: File, bytes: ByteArray)

    fun delete(file: File)

    object Default : DurableIo {
        override fun read(file: File): ByteArray? = if (file.exists()) file.readBytes() else null

        override fun write(file: File, bytes: ByteArray) {
            val dir = file.absoluteFile.parentFile ?: throw IOException("no directory")
            dir.mkdirs()
            val tmp = File(dir, file.name + ".tmp")
            try {
                FileOutputStream(tmp).use { out ->
                    out.write(bytes)
                    out.fd.sync()
                }
                Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (e: IOException) {
                tmp.delete()
                throw e
            }
            syncDir(dir)
        }

        override fun delete(file: File) {
            if (!file.exists()) return
            if (!file.delete() && file.exists()) throw IOException("could not delete ${file.name}")
            file.absoluteFile.parentFile?.let(::syncDir)
        }

        private fun syncDir(dir: File) {
            val ch = try {
                FileChannel.open(dir.toPath(), StandardOpenOption.READ)
            } catch (_: IOException) {
                return
            }
            ch.use { it.force(true) }
        }
    }
}
