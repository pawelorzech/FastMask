package com.fastmask.domain.model

import org.junit.Assert.assertEquals
import org.junit.Test

class RowMetadataFieldTest {

    @Test
    fun `default includes all four fields`() {
        assertEquals(
            setOf(
                RowMetadataField.DOMAIN,
                RowMetadataField.STATE,
                RowMetadataField.TIME,
                RowMetadataField.NOTE,
            ),
            RowMetadataField.DEFAULT,
        )
    }

    @Test
    fun `fromStored distinguishes null unset key from explicit empty string`() {
        assertEquals(RowMetadataField.DEFAULT, RowMetadataField.fromStored(null))
        assertEquals(emptySet<RowMetadataField>(), RowMetadataField.fromStored(""))
        assertEquals(emptySet<RowMetadataField>(), RowMetadataField.fromStored("   "))
    }

    @Test
    fun `encode produces canonical order and round trips subsets`() {
        val subset = setOf(RowMetadataField.NOTE, RowMetadataField.DOMAIN)
        val encoded = RowMetadataField.encode(subset)
        assertEquals("DOMAIN,NOTE", encoded)
        assertEquals(subset, RowMetadataField.fromStored(encoded))
        assertEquals("", RowMetadataField.encode(emptySet()))
        assertEquals(emptySet<RowMetadataField>(), RowMetadataField.fromStored(RowMetadataField.encode(emptySet())))
    }

    @Test
    fun `fromStored ignores unknown tokens when valid tokens exist and falls back to default when all are unknown`() {
        assertEquals(
            setOf(RowMetadataField.DOMAIN, RowMetadataField.TIME),
            RowMetadataField.fromStored(" DOMAIN , FUTURE_FIELD , TIME "),
        )
        assertEquals(RowMetadataField.DEFAULT, RowMetadataField.fromStored("CORRUPT_VALUE"))
    }
}
