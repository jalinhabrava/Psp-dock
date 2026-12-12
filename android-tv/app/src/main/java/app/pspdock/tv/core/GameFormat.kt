package app.pspdock.tv.core

/** File signatures provide format validation, not ownership or game compatibility. */
object GameFormat {
    private data class Signature(val offset: Int, val bytes: ByteArray)
    private val signatures = mapOf(
        "iso" to Signature(32769, "CD001".toByteArray(Charsets.US_ASCII)),
        "cso" to Signature(0, "CISO".toByteArray(Charsets.US_ASCII)),
        "chd" to Signature(0, "MComprHD".toByteArray(Charsets.US_ASCII)),
        "pbp" to Signature(0, byteArrayOf(0, 80, 66, 80))
    )
    val extensions = signatures.keys
    private val safeId = Regex("[a-f0-9]{64}[.](iso|cso|chd|pbp)")

    fun extension(name: String): String {
        val result = name.substringAfterLast('.', "").lowercase(java.util.Locale.ROOT)
        require(result in extensions) { "Elige un archivo ISO, CSO, CHD o PBP." }
        return result
    }

    fun signatureEnd(extension: String): Int = signatures.getValue(extension).let { it.offset + it.bytes.size }

    fun validates(extension: String, head: ByteArray): Boolean {
        val signature = signatures[extension] ?: return false
        return head.size >= signatureEnd(extension) &&
            signature.bytes.indices.all { head[signature.offset + it] == signature.bytes[it] }
    }

    fun validId(id: String): Boolean = safeId.matches(id)

    fun title(name: String): String = name.substringAfterLast('/').substringAfterLast('\\')
        .filter { !it.isISOControl() }.trim().take(180).ifEmpty { "Juego PSP" }
}
