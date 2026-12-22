package com.fastmask.domain.hygiene

import com.fastmask.domain.model.EmailState
import com.fastmask.testutil.mask
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class MaskHygieneAnalyzerTest {

    private val now = Instant.parse("2026-06-15T12:00:00Z")

    @Test
    fun `empty list returns empty report with no findings`() {
        val report = MaskHygieneAnalyzer.analyze(emptyList(), now)
        assertEquals(MaskHygieneReport.EMPTY, report)
        assertFalse(report.hasFindings)
        assertEquals(0, report.summary.totalFlaggedCount)
    }

    @Test
    fun `pending bucket classifies PENDING masks ordered oldest-first with null createdAt last`() {
        val newest = mask("p-new", state = EmailState.PENDING, createdAt = now.minusSeconds(60))
        val oldest = mask("p-old", state = EmailState.PENDING, createdAt = now.minusSeconds(10 * 86_400L))
        val middle = mask("p-mid", state = EmailState.PENDING, createdAt = now.minusSeconds(3 * 86_400L))
        val noTimestamp = mask("p-null", state = EmailState.PENDING, createdAt = null)
        val enabled = mask("e1", state = EmailState.ENABLED, createdAt = now.minusSeconds(20 * 86_400L))
        val deleted = mask("d1", state = EmailState.DELETED, createdAt = now.minusSeconds(30 * 86_400L))

        val report = MaskHygieneAnalyzer.analyze(
            listOf(newest, noTimestamp, enabled, deleted, oldest, middle),
            now,
        )

        assertEquals(listOf("p-old", "p-mid", "p-new", "p-null"), report.pending.map { it.id })
        assertEquals(4, report.summary.pendingCount)
    }

    @Test
    fun `unlabeled bucket classifies non-deleted masks with blank domain and description`() {
        val blankBoth = mask("u1", state = EmailState.ENABLED, forDomain = null, description = null, createdAt = now.minusSeconds(100))
        val whitespaceBoth = mask("u2", state = EmailState.DISABLED, forDomain = "   ", description = "\t", createdAt = now.minusSeconds(50))
        val pendingBlank = mask("u3", state = EmailState.PENDING, forDomain = "", description = "", createdAt = now.minusSeconds(10))
        val deletedBlank = mask("del", state = EmailState.DELETED, forDomain = null, description = null)
        val hasDomain = mask("dom", state = EmailState.ENABLED, forDomain = "example.com", description = null)
        val hasDescription = mask("desc", state = EmailState.ENABLED, forDomain = null, description = "Newsletter")

        val report = MaskHygieneAnalyzer.analyze(
            listOf(blankBoth, whitespaceBoth, pendingBlank, deletedBlank, hasDomain, hasDescription),
            now,
        )

        assertEquals(listOf("u3", "u2", "u1"), report.unlabeled.map { it.id })
        assertEquals(3, report.summary.unlabeledCount)
    }

    @Test
    fun `duplicate domains bucket normalizes http https and www variants and excludes deleted and singletons`() {
        val shopHttp = mask("s1", state = EmailState.DISABLED, forDomain = "http://www.Shop.example.com/cart")
        val shopHttps = mask("s2", state = EmailState.ENABLED, forDomain = "https://shop.example.com")
        val shopBare = mask("s3", state = EmailState.PENDING, forDomain = "shop.example.com")
        val shopDeleted = mask("s4", state = EmailState.DELETED, forDomain = "https://www.shop.example.com")

        val bankActive = mask("b1", state = EmailState.ENABLED, forDomain = "https://bank.example.org")
        val bankDeleted = mask("b2", state = EmailState.DELETED, forDomain = "http://www.bank.example.org")

        val newsA = mask("n1", state = EmailState.ENABLED, forDomain = "news.example.net")
        val newsB = mask("n2", state = EmailState.ENABLED, forDomain = "https://www.news.example.net")

        val single = mask("one", state = EmailState.ENABLED, forDomain = "solo.example.com")

        val report = MaskHygieneAnalyzer.analyze(
            listOf(shopHttp, shopHttps, shopBare, shopDeleted, bankActive, bankDeleted, newsA, newsB, single),
            now,
        )

        assertEquals(2, report.duplicateDomains.size)
        assertEquals(2, report.summary.duplicateDomainCount)
        assertEquals(5, report.summary.duplicateMaskCount)

        // Largest group first, then alphabetical; inside each group ShareMaskResolver sorts ENABLED -> PENDING -> DISABLED.
        val firstGroup = report.duplicateDomains[0]
        assertEquals("shop.example.com", firstGroup.host)
        assertEquals(listOf("s2", "s3", "s1"), firstGroup.masks.map { it.id })

        val secondGroup = report.duplicateDomains[1]
        assertEquals("news.example.net", secondGroup.host)
        assertEquals(listOf("n1", "n2"), secondGroup.masks.map { it.id })
    }

    @Test
    fun `dormant bucket classifies only ENABLED masks strictly older than 180 days using lastMessageAt or createdAt`() {
        val exactCutoff = now.minusSeconds(180L * 86_400L)

        val exactly180Days = mask(
            id = "boundary-exact",
            state = EmailState.ENABLED,
            createdAt = exactCutoff,
            lastMessageAt = null,
        )
        val oneSecondOver = mask(
            id = "dormant-created",
            state = EmailState.ENABLED,
            createdAt = exactCutoff.minusSeconds(1),
            lastMessageAt = null,
        )
        val oldCreatedRecentMessage = mask(
            id = "recent-msg",
            state = EmailState.ENABLED,
            createdAt = exactCutoff.minusSeconds(100 * 86_400L),
            lastMessageAt = now.minusSeconds(5 * 86_400L),
        )
        val oldMessage = mask(
            id = "dormant-msg",
            state = EmailState.ENABLED,
            createdAt = exactCutoff.minusSeconds(100 * 86_400L),
            lastMessageAt = exactCutoff.minusSeconds(30 * 86_400L),
        )
        val oldPending = mask(
            id = "old-pending",
            state = EmailState.PENDING,
            createdAt = exactCutoff.minusSeconds(50 * 86_400L),
        )
        val oldDisabled = mask(
            id = "old-disabled",
            state = EmailState.DISABLED,
            createdAt = exactCutoff.minusSeconds(50 * 86_400L),
        )
        val oldDeleted = mask(
            id = "old-deleted",
            state = EmailState.DELETED,
            createdAt = exactCutoff.minusSeconds(50 * 86_400L),
        )
        val noTimestamps = mask(
            id = "no-ts",
            state = EmailState.ENABLED,
            createdAt = null,
            lastMessageAt = null,
        )

        val report = MaskHygieneAnalyzer.analyze(
            listOf(
                exactly180Days,
                oneSecondOver,
                oldCreatedRecentMessage,
                oldMessage,
                oldPending,
                oldDisabled,
                oldDeleted,
                noTimestamps,
            ),
            now,
        )

        // Oldest lastActivityAt first.
        assertEquals(listOf("dormant-msg", "dormant-created"), report.dormant.map { it.id })
        assertEquals(2, report.summary.dormantCount)
        assertTrue(report.hasFindings)
    }
}
