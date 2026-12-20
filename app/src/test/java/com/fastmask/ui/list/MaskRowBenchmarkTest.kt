package com.fastmask.ui.list

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.MaskedEmail
import com.fastmask.ui.theme.FastMaskTheme
import java.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MaskRowBenchmarkTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun generateMasks(count: Int, nowSec: Long): List<MaskedEmail> = List(count) { i ->
        val created = Instant.ofEpochSecond(nowSec - (i + 1) * 3_600L)
        MaskedEmail(
            id = "mask-$i",
            email = "long.prefix.account.item$i.suffix$i@fastmail.com",
            state = when (i % 10) {
                0 -> EmailState.DISABLED
                9 -> EmailState.DELETED
                else -> EmailState.ENABLED
            },
            forDomain = "service$i.example.com",
            description = if (i % 2 == 0) "Subscription account #$i" else null,
            createdBy = "FastMask",
            url = null,
            emailPrefix = null,
            createdAt = created,
            lastMessageAt = if (i % 3 == 0) null else created,
        )
    }

    @Test
    fun benchmarkThousandMaskListScrollCompositionAndLayout() {
        val nowSec = 1_750_000_000L
        val masks = generateMasks(1_000, nowSec)
        val listState = LazyListState()
        lateinit var scope: CoroutineScope

        composeRule.setContent {
            scope = rememberCoroutineScope()
            FastMaskTheme {
                Box(Modifier.width(390.dp).height(800.dp)) {
                    LazyColumn(state = listState) {
                        itemsIndexed(
                            items = masks,
                            key = { _, e -> e.id },
                            contentType = { _, _ -> "mask-row" },
                        ) { index, email ->
                            MaskRow(
                                email = email,
                                index = index,
                                count = masks.size,
                                nowSec = nowSec,
                                highlighted = false,
                                onOpen = {},
                                onCopy = { true },
                                onToggleState = {},
                                onRequestArchive = {},
                            )
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()

        // Warm up JIT and Compose caches across initial pages.
        for (page in 1..3) {
            composeRule.runOnIdle { scope.launch { listState.scrollToItem(page * 20) } }
            composeRule.waitForIdle()
        }

        // Measure jumping across 10 fresh viewports (200 rows) in the 1,000-mask list.
        val jumps = 10
        val stride = 80
        val startNs = System.nanoTime()
        for (j in 0 until jumps) {
            val target = 100 + j * stride
            composeRule.runOnIdle { scope.launch { listState.scrollToItem(target) } }
            composeRule.waitForIdle()
        }
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0
        val visibleCount = listState.layoutInfo.visibleItemsInfo.size.coerceAtLeast(1)
        val estimatedRowsComposed = jumps * visibleCount
        val perRowMs = elapsedMs / estimatedRowsComposed

        println(
            "BENCHMARK MaskRow 1000-list: totalMs=${"%.2f".format(elapsedMs)}, " +
                "jumps=$jumps, visiblePerViewport=$visibleCount, " +
                "estimatedRows=$estimatedRowsComposed, msPerRow=${"%.3f".format(perRowMs)}",
        )
        assertTrue("Expected at least one visible row", visibleCount > 0)
    }
}
