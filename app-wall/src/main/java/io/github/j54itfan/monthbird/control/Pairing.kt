package io.github.monthbirdapp.monthbird.control

import android.graphics.Bitmap
import android.graphics.Color
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter

/** Pairing payload encoded in the wall unit's QR code. */
data class PairInfo(val host: String, val port: Int) {
    fun encode(): String = "monthbird://pair?host=$host&port=$port"

    companion object {
        const val SCHEME_PREFIX = "monthbird://pair?"

        /** Parses a scanned QR payload; null if it is not a Monthbird pairing code. */
        fun parse(raw: String): PairInfo? {
            if (!raw.startsWith(SCHEME_PREFIX)) return null
            val params = raw.removePrefix(SCHEME_PREFIX)
                .split('&')
                .mapNotNull {
                    val i = it.indexOf('=')
                    if (i <= 0) null else it.substring(0, i) to it.substring(i + 1)
                }
                .toMap()
            val host = params["host"]?.trim() ?: return null
            if (host.isEmpty()) return null
            val port = params["port"]?.toIntOrNull() ?: ControlViewModel.DEFAULT_PORT
            return PairInfo(host, port)
        }
    }
}

/** Renders [text] as a square QR bitmap with a quiet zone. */
fun qrBitmap(text: String, size: Int): Bitmap {
    val hints = mapOf(EncodeHintType.MARGIN to 2, EncodeHintType.ERROR_CORRECTION to com.google.zxing.qrcode.decoder.ErrorCorrectionLevel.M)
    val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, hints)
    val pixels = IntArray(size * size)
    for (y in 0 until size) {
        for (x in 0 until size) {
            pixels[y * size + x] = if (matrix[x, y]) Color.BLACK else Color.WHITE
        }
    }
    return Bitmap.createBitmap(pixels, size, size, Bitmap.Config.RGB_565)
}

/** First non-loopback IPv4 address of this device, e.g. 192.168.16.244; null if none. */
fun localLanAddress(): String? =
    java.net.NetworkInterface.getNetworkInterfaces().asSequence()
        .filter { it.isUp && !it.isLoopback }
        .flatMap { it.inetAddresses.asSequence() }
        .filterIsInstance<java.net.Inet4Address>()
        .filter { !it.isLoopbackAddress && !it.isLinkLocalAddress }
        .map { it.hostAddress }
        .firstOrNull()
