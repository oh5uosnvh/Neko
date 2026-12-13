package io.nekohasekai.sagernet.ktx

import java.io.Reader
import java.io.StringReader

/** Provides cancellation checkpoints while streaming into synchronous JSON/YAML parsers. */
internal fun checkingReader(text: String, checkpoint: () -> Unit): Reader {
    val input = StringReader(text)
    return object : Reader() {
        override fun read(buffer: CharArray, offset: Int, length: Int): Int {
            checkpoint()
            return input.read(buffer, offset, length)
        }

        override fun close() = input.close()
    }
}
