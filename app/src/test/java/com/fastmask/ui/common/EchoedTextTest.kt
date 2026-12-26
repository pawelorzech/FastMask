package com.fastmask.ui.common

import org.junit.Assert.assertEquals
import org.junit.Test

class EchoedTextTest {

    @Test
    fun `late answers do not overwrite faster typing`() {
        val field = EchoedText("")
        field.type("B")
        field.type("Ba")
        field.onOwnerValue("B")
        field.type("Bar")
        assertEquals("Bar", field.text)
        field.onOwnerValue("Bar")
        assertEquals("Bar", field.text)
    }

    @Test
    fun `skipped answers are settled by the newest one`() {
        val field = EchoedText("")
        field.type("B")
        field.type("Ba")
        field.type("Bar")
        field.onOwnerValue("Bar")
        field.onOwnerValue("B")
        assertEquals("a value the owner sets later wins", "B", field.text)
    }

    @Test
    fun `a value from outside replaces the text`() {
        val field = EchoedText("")
        field.type("Lis")
        field.onOwnerValue("Lis")
        field.onOwnerValue("")
        assertEquals("", field.text)
    }
}
