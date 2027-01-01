package com.fastmask.domain.model

import org.junit.Assert.assertEquals
import org.junit.Test

class RowMetadataFieldTest {

    @Test
    fun `default enables all four fields in declaration order`() {
        assertEquals(
            listOf(
                RowMetadataField.DOMAIN,
                RowMetadataField.STATE,
                RowMetadataField.TIME,
                RowMetadataField.NOTE,
            ),
            RowMetadataField.DEFAULT.toList(),
        )
    }

    @Test
    fun `parseStored treats null as all fields enabled`() {
        assertEquals(RowMetadataField.DEFAULT, RowMetadataField.parseStored(null))
    }

    @Test
    fun `parseStored treats empty or blank string as address-only empty set`() {
        assertEquals(emptySet<RowMetadataField>(), RowMetadataField.parseStored(""))
        assertEquals(emptySet<RowMetadataField>(), RowMetadataField.parseStored("   "))
    }

    @Test
    fun `serialize and parseStored round-trip subsets in canonical order`() {
        val subset = setOf(RowMetadataField.NOTE, RowMetadataField.DOMAIN)
        val serialized = RowMetadataField.serialize(subset)

        assertEquals("DOMAIN,NOTE", serialized)
        assertEquals(
            listOf(RowMetadataField.DOMAIN, RowMetadataField.NOTE),
            RowMetadataField.parseStored(serialized).toList(),
        )
    }

    @Test
    fun `serialize empty set produces empty string`() {
        assertEquals("", RowMetadataField.serialize(emptySet()))
    }

    @Test
    fun `parseStored ignores unknown tokens when valid tokens exist and falls back to default when none match`() {
        assertEquals(
            setOf(RowMetadataField.DOMAIN, RowMetadataField.TIME),
            RowMetadataField.parseStored("TIME, FUTURE_FIELD, DOMAIN"),
        )
        assertEquals(
            RowMetadataField.DEFAULT,
            RowMetadataField.parseStored("UNKNOWN_A,UNKNOWN_B"),
        )
    }
}
