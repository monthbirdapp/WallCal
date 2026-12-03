package com.monthbird.app.crypto

/**
 * Lowercase hex encoding.
 *
 * `"%02x".format(byte)` builds a [java.util.Formatter] per call, and each one
 * reads the default locale — which walks `Enum.ordinal()` through reflection.
 * These helpers sit on the signing path (every request hashes its body) and on
 * feed cache naming, where a stack sample on the reference RK3326 caught
 * `Formatter.<init>` burning time that has nothing to do with the work.
 *
 * The table is 256 two-character strings; lookup is an array index.
 */
object Hex {

    private val DIGITS = "0123456789abcdef".toCharArray()
    private val PAIRS = Array(256) { i ->
        charArrayOf(DIGITS[i ushr 4], DIGITS[i and 0x0F])
    }

    /** Lowercase hex of [bytes], no separators. */
    fun encode(bytes: ByteArray): String {
        val out = CharArray(bytes.size * 2)
        var i = 0
        for (b in bytes) {
            val pair = PAIRS[b.toInt() and 0xFF]
            out[i++] = pair[0]
            out[i++] = pair[1]
        }
        return String(out)
    }

    /** Lowercase hex of the first [count] bytes. */
    fun encode(bytes: ByteArray, count: Int): String =
        encode(if (count >= bytes.size) bytes else bytes.copyOf(count))
}
