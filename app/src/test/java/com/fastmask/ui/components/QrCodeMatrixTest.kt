package com.fastmask.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class QrCodeMatrixTest {

    @Test
    fun payloadFormatsPlainAndMailtoWithoutDuplicatingScheme() {
        val address = "coffee.shop.4829@fastmail.com"
        assertEquals(address, QrCodeMatrix.payload(address, includeMailto = false))
        assertEquals("mailto:$address", QrCodeMatrix.payload(address, includeMailto = true))
        assertEquals("mailto:$address", QrCodeMatrix.payload("mailto:$address", includeMailto = true))
    }

    @Test
    fun encodesPlainAddressIntoNonEmptySquareMatrix() {
        val matrix = QrCodeMatrix.encode("coffee.shop.4829@fastmail.com", includeMailto = false)
        assertTrue("QR version 1+ must be at least 21x21", matrix.size >= 21)

        var darkCount = 0
        var lightCount = 0
        for (y in 0 until matrix.size) {
            for (x in 0 until matrix.size) {
                if (matrix[x, y]) darkCount++ else lightCount++
            }
        }
        assertTrue("Expected dark modules", darkCount > 0)
        assertTrue("Expected light modules", lightCount > 0)
    }

    @Test
    fun encodesMailtoDifferentlyFromPlainAddress() {
        val address = "coffee.shop.4829@fastmail.com"
        val plain = QrCodeMatrix.encode(address, includeMailto = false)
        val mailto = QrCodeMatrix.encode(address, includeMailto = true)
        assertNotEquals(plain, mailto)
    }

    @Test
    fun encodesDeterministicMatrixForSameInput() {
        val address = "sharp.flame138@fastmail.com"
        assertEquals(
            QrCodeMatrix.encode(address, includeMailto = true),
            QrCodeMatrix.encode(address, includeMailto = true),
        )
    }
}
