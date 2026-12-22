package com.fastmask.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

class NatoPhoneticTest {

    @Test
    fun spellsAllLowercaseLetters() {
        val expected = listOf(
            "Alfa", "Bravo", "Charlie", "Delta", "Echo", "Foxtrot", "Golf",
            "Hotel", "India", "Juliett", "Kilo", "Lima", "Mike", "November",
            "Oscar", "Papa", "Quebec", "Romeo", "Sierra", "Tango", "Uniform",
            "Victor", "Whiskey", "X-ray", "Yankee", "Zulu",
        )
        val tokens = NatoPhonetic.spell("abcdefghijklmnopqrstuvwxyz")
        assertEquals(26, tokens.size)
        assertEquals(expected, tokens.map { it.word })
    }

    @Test
    fun handlesUppercaseLettersCaseInsensitively() {
        val tokens = NatoPhonetic.spell("Az")
        assertEquals(
            listOf(PhoneticToken('A', "Alfa"), PhoneticToken('z', "Zulu")),
            tokens,
        )
    }

    @Test
    fun spellsAllDigits() {
        val expected = listOf(
            "Zero", "One", "Two", "Three", "Four",
            "Five", "Six", "Seven", "Eight", "Nine",
        )
        val tokens = NatoPhonetic.spell("0123456789")
        assertEquals(expected, tokens.map { it.word })
    }

    @Test
    fun spellsEmailSymbolsAndFallback() {
        val tokens = NatoPhonetic.spell("@._-+!")
        assertEquals(
            listOf("At", "Dot", "Underscore", "Dash", "Plus", "!"),
            tokens.map { it.word },
        )
    }

    @Test
    fun spellsFullMaskedEmailAddress() {
        val tokens = NatoPhonetic.spell("a.1_b@x.io")
        assertEquals(
            listOf("Alfa", "Dot", "One", "Underscore", "Bravo", "At", "X-ray", "Dot", "India", "Oscar"),
            tokens.map { it.word },
        )
    }
}
