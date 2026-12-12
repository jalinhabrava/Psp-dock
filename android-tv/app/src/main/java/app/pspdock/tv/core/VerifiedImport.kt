package app.pspdock.tv.core

import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.InterruptedIOException
import java.security.MessageDigest
import java.util.UUID

/**
 * Writes only to the caller's private library. The supplied source is read-only.
 * A file becomes visible only after rereading its full SHA-256 and checking its signature.
 */
object VerifiedImport {
    const val MAX_BYTES = 8L * 1024 * 1024 * 1024
    const val FREE_RESERVE = 64L * 1024 * 1024
    data class Result(val id: String, val bytes: Long, val sha256: String, val alreadyPresent: Boolean)
    enum class Stage { COPYING, VERIFYING }

    fun copy(
        source: InputStream,
        directory: File,
        name: String,
        expectedSize: Long?,
        cancelled: () -> Boolean,
        availableBytes: () -> Long,
        progress: (Long, Stage) -> Unit
    ): Result {
        val extension = GameFormat.extension(name)
        require(expectedSize == null || expectedSize in 1..MAX_BYTES) { "Tamaño de juego no admitido." }
        val prefix = GameFormat.signatureEnd(extension)
        require(expectedSize == null || expectedSize >= prefix) { "El archivo recibido está vacío o incompleto." }
        require(directory.isDirectory || directory.mkdirs()) { "No se puede abrir la biblioteca local." }
        if (expectedSize != null) require(availableBytes() >= expectedSize + FREE_RESERVE) {
            "No hay espacio suficiente para importar el juego."
        }
        val temporary = File(directory, ".import-" + UUID.randomUUID() + ".part")
        var total = 0L
        val digest = MessageDigest.getInstance("SHA-256")
        fun checkCancelled() {
            if (cancelled() || Thread.currentThread().isInterrupted) {
                throw InterruptedIOException("Importación cancelada.")
            }
        }
        val chunk = ByteArray(256 * 1024)
        fun readSome(offset: Int, length: Int): Int {
            repeat(16) {
                checkCancelled()
                val count = source.read(chunk, offset, length)
                if (count != 0) return count
            }
            throw IllegalArgumentException("El proveedor no entrega datos.")
        }
        // Providers may stream a multi-gigabyte file without reporting its size.
        // Read only through the signature before touching disk. Keep the prefix
        // in the first chunk so unseekable SAF streams never need a second pass.
        var filled = 0
        while (filled < prefix) {
            val count = readSome(filled, prefix - filled)
            require(count > 0) { "El archivo recibido está vacío o incompleto." }
            filled += count
        }
        require(GameFormat.validates(extension, chunk)) {
            "El contenido no corresponde al formato de juego seleccionado."
        }
        checkCancelled()
        try {
            FileOutputStream(temporary).use { output ->
                var count = filled
                while (count > 0) {
                    checkCancelled()
                    require(total <= MAX_BYTES - count) { "El archivo supera el límite de importación." }
                    require(expectedSize == null || total <= expectedSize - count) {
                        "El archivo supera el tamaño indicado por el proveedor."
                    }
                    require(availableBytes() >= count + FREE_RESERVE) { "El dispositivo se está quedando sin espacio." }
                    output.write(chunk, 0, count)
                    digest.update(chunk, 0, count)
                    total += count
                    progress(total, Stage.COPYING)
                    // At most one byte beyond the limit is needed to distinguish EOF from overflow.
                    val remaining = (expectedSize ?: MAX_BYTES) - total
                    count = readSome(0, minOf(chunk.size.toLong(), remaining + 1).toInt())
                }
                output.fd.sync()
            }
            checkCancelled()
            require(total > 0 && (expectedSize == null || total == expectedSize)) {
                "El archivo recibido está vacío o incompleto."
            }
            val hash = digest.digest().toHex()
            progress(total, Stage.VERIFYING)
            val diskHash = hashFile(temporary, cancelled)
            require(diskHash == hash) { "La copia no supera la verificación de integridad." }
            checkCancelled()
            val id = hash + "." + extension
            val destination = File(directory, id)
            val present = destination.exists()
            if (present) {
                require(destination.isFile && destination.length() == total &&
                    hashFile(destination, cancelled) == hash) { "Hay una copia local dañada; no se reemplazará automáticamente." }
                check(temporary.delete()) { "No se pudo retirar el temporal verificado." }
            } else {
                check(temporary.renameTo(destination)) { "No se pudo finalizar la importación." }
            }
            return Result(id, total, hash, present)
        } finally {
            if (temporary.exists()) temporary.delete()
        }
    }

    fun hashFile(file: File, cancelled: () -> Boolean = { false }): String {
        val hash = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { stream ->
            val buffer = ByteArray(256 * 1024)
            while (true) {
                if (cancelled() || Thread.currentThread().isInterrupted) {
                    throw InterruptedIOException("Verificación cancelada.")
                }
                val count = stream.read(buffer)
                if (count < 0) break
                if (count > 0) hash.update(buffer, 0, count)
            }
        }
        return hash.digest().toHex()
    }

    private fun ByteArray.toHex() = joinToString("") { "%02x".format(it.toInt() and 255) }
}
