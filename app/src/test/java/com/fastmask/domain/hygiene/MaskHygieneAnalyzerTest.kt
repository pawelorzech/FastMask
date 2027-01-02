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

    @Test
    fun `totalFlaggedCount deduplicates masks appearing in multiple buckets while preserving per-bucket counts`() {
        val dormantTime = now.minusSeconds(200L * 86_400L)

        // Single mask in both PENDING and UNLABELED.
        val pendingUnlabeled = mask(
            id = "m-pending-unlabeled",
            state = EmailState.PENDING,
            forDomain = null,
            description = null,
            createdAt = now.minusSeconds(3_600L),
        )
        // Single mask in both UNLABELED and DORMANT.
        val dormantUnlabeled = mask(
            id = "m-dormant-unlabeled",
            state = EmailState.ENABLED,
            forDomain = "",
            description = "   ",
            createdAt = dormantTime,
        )
        // Two masks sharing a domain: one is also PENDING, one is also DORMANT.
        val dupPending = mask(
            id = "m-dup-pending",
            state = EmailState.PENDING,
            forDomain = "https://shop.example.com",
            createdAt = now.minusSeconds(7_200L),
        )
        val dupDormant = mask(
            id = "m-dup-dormant",
            state = EmailState.ENABLED,
            forDomain = "www.shop.example.com",
            createdAt = dormantTime,
        )

        val singleOverlapReport = MaskHygieneAnalyzer.analyze(listOf(pendingUnlabeled), now)
        assertEquals(1, singleOverlapReport.summary.pendingCount)
        assertEquals(1, singleOverlapReport.summary.unlabeledCount)
        assertEquals(1, singleOverlapReport.summary.totalFlaggedCount)
        assertTrue(singleOverlapReport.hasFindings)

        val multiOverlapReport = MaskHygieneAnalyzer.analyze(
            listOf(pendingUnlabeled, dormantUnlabeled, dupPending, dupDormant),
            now,
        )
        assertEquals(2, multiOverlapReport.summary.pendingCount)
        assertEquals(2, multiOverlapReport.summary.unlabeledCount)
        assertEquals(1, multiOverlapReport.summary.duplicateDomainCount)
        assertEquals(2, multiOverlapReport.summary.duplicateMaskCount)
        assertEquals(2, multiOverlapReport.summary.dormantCount)
        // Sum of per-bucket counts is 8, but only 4 distinct masks are flagged.
        assertEquals(4, multiOverlapReport.summary.totalFlaggedCount)
        assertTrue(multiOverlapReport.hasFindings)
    }

    @Test
    fun `nextDormancyDeadlineMillis returns earliest strict cutoff for non-dormant ENABLED masks`() {
        val thresholdSeconds = MaskHygieneAnalyzer.DORMANT_THRESHOLD_DAYS * 86_400L
        val exactCutoff = now.minusSeconds(thresholdSeconds)

        assertEquals(null, MaskHygieneAnalyzer.nextDormancyDeadlineMillis(emptyList(), now))

        val alreadyDormant = mask(
            id = "already-dormant",
            state = EmailState.ENABLED,
            createdAt = exactCutoff.minusSeconds(1),
        )
        val pendingMask = mask(
            id = "pending",
            state = EmailState.PENDING,
            createdAt = exactCutoff.plusSeconds(10),
        )
        val disabledMask = mask(
            id = "disabled",
            state = EmailState.DISABLED,
            createdAt = exactCutoff.plusSeconds(10),
        )
        val deletedMask = mask(
            id = "deleted",
            state = EmailState.DELETED,
            createdAt = exactCutoff.plusSeconds(10),
        )
        val noTimestamp = mask(
            id = "no-ts",
            state = EmailState.ENABLED,
            createdAt = null,
            lastMessageAt = null,
        )
        assertEquals(
            null,
            MaskHygieneAnalyzer.nextDormancyDeadlineMillis(
                listOf(alreadyDormant, pendingMask, disabledMask, deletedMask, noTimestamp),
                now,
            ),
        )

        val soonest = mask(
            id = "soonest",
            state = EmailState.ENABLED,
            createdAt = exactCutoff.plusSeconds(30),
        )
        val later = mask(
            id = "later",
            state = EmailState.ENABLED,
            createdAt = now.minusSeconds(60),
        )
        val deadlineMs = MaskHygieneAnalyzer.nextDormancyDeadlineMillis(
            listOf(alreadyDormant, later, soonest, pendingMask),
            now,
        )
        val expectedDeadlineMs = now.plusSeconds(30).toEpochMilli() + 1L
        assertEquals(expectedDeadlineMs, deadlineMs)

        // One millisecond before the deadline it is still non-dormant; at the deadline it is dormant.
        val beforeDeadline = MaskHygieneAnalyzer.analyze(listOf(soonest), Instant.ofEpochMilli(expectedDeadlineMs - 1L))
        assertEquals(0, beforeDeadline.summary.dormantCount)

        val atDeadline = MaskHygieneAnalyzer.analyze(listOf(soonest), Instant.ofEpochMilli(expectedDeadlineMs))
        assertEquals(listOf("soonest"), atDeadline.dormant.map { it.id })
    }

    @Test
    fun `summarize matches analyze summary across empty, duplicate, dormant, deleted, and overlapping masks`() {
        assertEquals(MaskHygieneSummary.EMPTY, MaskHygieneAnalyzer.summarize(emptyList(), now))

        val exactCutoff = now.minusSeconds(MaskHygieneAnalyzer.DORMANT_THRESHOLD_DAYS * 86_400L)
        val masks = listOf(
            // Pending + unlabeled overlap
            mask("p-unlabeled", state = EmailState.PENDING, forDomain = null, description = null, createdAt = now.minusSeconds(60)),
            // Dormant + unlabeled overlap
            mask("d-unlabeled", state = EmailState.ENABLED, forDomain = " ", description = "", createdAt = exactCutoff.minusSeconds(1)),
            // Boundary non-dormant clean mask
            mask("clean-boundary", state = EmailState.ENABLED, forDomain = "clean.example.com", description = "Clean", createdAt = exactCutoff),
            // Deleted masks (must be ignored by all buckets and duplicate grouping)
            mask("del-1", state = EmailState.DELETED, forDomain = null, description = null, createdAt = exactCutoff.minusSeconds(500)),
            mask("del-2", state = EmailState.DELETED, forDomain = "https://dup.example.com", description = "Del"),
            // Triple duplicate domain where one is pending and one is dormant
            mask("dup-1", state = EmailState.PENDING, forDomain = "http://www.dup.example.com/a", description = "A", createdAt = now.minusSeconds(120)),
            mask("dup-2", state = EmailState.ENABLED, forDomain = "https://DUP.example.com", description = "B", createdAt = exactCutoff.minusSeconds(10)),
            mask("dup-3", state = EmailState.DISABLED, forDomain = "dup.example.com", description = "C", createdAt = now.minusSeconds(300)),
            // Pair duplicate domain
            mask("pair-1", state = EmailState.ENABLED, forDomain = "pair.example.org", description = "P1", createdAt = now.minusSeconds(10)),
            mask("pair-2", state = EmailState.ENABLED, forDomain = "https://www.pair.example.org", description = "P2", createdAt = now.minusSeconds(20)),
            // Singleton domain (not duplicate)
            mask("solo", state = EmailState.ENABLED, forDomain = "solo.example.net", description = "Solo", createdAt = now.minusSeconds(30)),
        )

        val report = MaskHygieneAnalyzer.analyze(masks, now)
        val summary = MaskHygieneAnalyzer.summarize(masks, now)

        assertEquals(report.summary, summary)
        assertEquals(2, summary.pendingCount)
        assertEquals(2, summary.unlabeledCount)
        assertEquals(2, summary.duplicateDomainCount)
        assertEquals(5, summary.duplicateMaskCount)
        assertEquals(2, summary.dormantCount)
        assertEquals(7, summary.totalFlaggedCount)
        assertTrue(summary.hasFindings)
    }

    @Test
    fun `summary countOf and firstNonEmptyBucket follow canonical bucket priority`() {
        assertEquals(null, MaskHygieneSummary.EMPTY.firstNonEmptyBucket())

        val dormantOnly = MaskHygieneSummary(dormantCount = 1, totalFlaggedCount = 1)
        assertEquals(MaskHygieneBucket.DORMANT, dormantOnly.firstNonEmptyBucket())
        assertEquals(1, dormantOnly.countOf(MaskHygieneBucket.DORMANT))
        assertEquals(0, dormantOnly.countOf(MaskHygieneBucket.PENDING))

        val duplicatesAndDormant = MaskHygieneSummary(
            duplicateDomainCount = 1,
            duplicateMaskCount = 2,
            dormantCount = 1,
            totalFlaggedCount = 3,
        )
        assertEquals(MaskHygieneBucket.DUPLICATE_DOMAINS, duplicatesAndDormant.firstNonEmptyBucket())
        assertEquals(2, duplicatesAndDormant.countOf(MaskHygieneBucket.DUPLICATE_DOMAINS))

        val unlabeledAndDuplicates = duplicatesAndDormant.copy(unlabeledCount = 1, totalFlaggedCount = 4)
        assertEquals(MaskHygieneBucket.UNLABELED, unlabeledAndDuplicates.firstNonEmptyBucket())

        val allBuckets = unlabeledAndDuplicates.copy(pendingCount = 1, totalFlaggedCount = 5)
        assertEquals(MaskHygieneBucket.PENDING, allBuckets.firstNonEmptyBucket())
    }
}
