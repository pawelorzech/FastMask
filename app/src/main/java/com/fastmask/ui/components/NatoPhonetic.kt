package com.fastmask.ui.components

/**
 * A single character and its spoken NATO phonetic / email symbol representation.
 */
data class PhoneticToken(
    val character: Char,
    val word: String,
)

/**
 * Offline NATO phonetic alphabet and email symbol speller.
 */
object NatoPhonetic {

    private val letterMap: Map<Char, String> = mapOf(
        'a' to "Alfa",
        'b' to "Bravo",
        'c' to "Charlie",
        'd' to "Delta",
        'e' to "Echo",
        'f' to "Foxtrot",
        'g' to "Golf",
        'h' to "Hotel",
        'i' to "India",
        'j' to "Juliett",
        'k' to "Kilo",
        'l' to "Lima",
        'm' to "Mike",
        'n' to "November",
        'o' to "Oscar",
        'p' to "Papa",
        'q' to "Quebec",
        'r' to "Romeo",
        's' to "Sierra",
        't' to "Tango",
        'u' to "Uniform",
        'v' to "Victor",
        'w' to "Whiskey",
        'x' to "X-ray",
        'y' to "Yankee",
        'z' to "Zulu",
    )

    private val digitMap: Map<Char, String> = mapOf(
        '0' to "Zero",
        '1' to "One",
        '2' to "Two",
        '3' to "Three",
        '4' to "Four",
        '5' to "Five",
        '6' to "Six",
        '7' to "Seven",
        '8' to "Eight",
        '9' to "Nine",
    )

    private val symbolMap: Map<Char, String> = mapOf(
        '@' to "At",
        '.' to "Dot",
        '_' to "Underscore",
        '-' to "Dash",
        '+' to "Plus",
    )

    /** Returns the spoken word for a single [character]. */
    fun wordFor(character: Char): String {
        val lower = character.lowercaseChar()
        return letterMap[lower]
            ?: digitMap[character]
            ?: symbolMap[character]
            ?: character.toString()
    }

    /** Breaks [input] into character-by-character [PhoneticToken] entries. */
    fun spell(input: String): List<PhoneticToken> =
        input.map { ch -> PhoneticToken(character = ch, word = wordFor(ch)) }
}
