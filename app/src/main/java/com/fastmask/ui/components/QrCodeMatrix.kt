package com.fastmask.ui.components

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

/**
 * Square boolean matrix of QR code modules (true = dark module, false = light module).
 */
class QrCodeMatrix(
    val size: Int,
    private val modules: BooleanArray,
) {
    init {
        require(size > 0) { "QR matrix size must be positive" }
        require(modules.size == size * size) {
            "Expected ${size * size} modules for size $size, got ${modules.size}"
        }
    }

    operator fun get(x: Int, y: Int): Boolean = modules[y * size + x]

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is QrCodeMatrix) return false
        return size == other.size && modules.contentEquals(other.modules)
    }

    override fun hashCode(): Int = 31 * size + modules.contentHashCode()

    companion object {
        private const val MAILTO_SCHEME = "mailto:"

        /** Formats [address] as plain text or a `mailto:` URI without duplicating the scheme. */
        fun payload(address: String, includeMailto: Boolean): String {
            if (!includeMailto) return address
            return if (address.startsWith(MAILTO_SCHEME, ignoreCase = true)) {
                address
            } else {
                "$MAILTO_SCHEME$address"
            }
        }

        /** Encodes [address] (optionally prefixed with `mailto:`) into a native-size [QrCodeMatrix]. */
        fun encode(address: String, includeMailto: Boolean = false): QrCodeMatrix {
            val content = payload(address, includeMailto)
            val hints = mapOf(
                EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
                EncodeHintType.MARGIN to 0,
                EncodeHintType.CHARACTER_SET to "UTF-8",
            )
            val bitMatrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, 0, 0, hints)
            val size = bitMatrix.width
            val modules = BooleanArray(size * size)
            for (y in 0 until size) {
                val rowOffset = y * size
                for (x in 0 until size) {
                    modules[rowOffset + x] = bitMatrix.get(x, y)
                }
            }
            return QrCodeMatrix(size = size, modules = modules)
        }
    }
}
