package io.nekohasekai.sagernet.group

/** A null payload means file export. Count before invoking the potentially expensive encoder. */
internal object GroupClipboardExport {
    private const val MAX_NODES = 200L
    private const val MAX_BYTES = 192 * 1024

    fun payloadOrNull(count: Long, encode: () -> String?): String? {
        if (!canEncode(count)) return null
        return encode()?.takeIf { it.toByteArray(Charsets.UTF_8).size <= MAX_BYTES }
    }

    fun canEncode(count: Long): Boolean = count <= MAX_NODES

    inline fun deliver(payload: String?, openFile: () -> Unit, copy: (String) -> Unit) {
        if (payload == null) openFile() else copy(payload)
    }
}
