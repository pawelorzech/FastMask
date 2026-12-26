package com.fastmask.ui.common

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue

/**
 * Text of a field whose owner answers a frame or more late (a ViewModel state built with `combine`).
 *
 * Feeding that late value straight back into the field makes fast typing lose or reorder letters. The field shows
 * its own [text] at once; the owner's value replaces it only when it is not an answer to something typed here.
 */
internal class EchoedText(initial: String) {
    var text by mutableStateOf(initial)
        private set

    private val unanswered = ArrayDeque<String>()

    fun type(typed: String) {
        text = typed
        unanswered.addLast(typed)
    }

    fun onOwnerValue(value: String) {
        val answered = unanswered.indexOf(value)
        if (answered >= 0) {
            repeat(answered + 1) { unanswered.removeFirst() }
        } else {
            unanswered.clear()
            text = value
        }
    }
}

@Composable
internal fun rememberEchoedText(ownerValue: String): EchoedText {
    val echoed = remember { EchoedText(ownerValue) }
    LaunchedEffect(ownerValue) { echoed.onOwnerValue(ownerValue) }
    return echoed
}
