package com.fastmask.domain.hygiene

import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.MaskedEmail
import com.fastmask.domain.share.ShareMaskResolver
import java.time.Instant

enum class MaskHygieneBucket {
    PENDING,
    UNLABELED,
    DUPLICATE_DOMAINS,
    DORMANT,
}

data class DuplicateDomainGroup(
    val host: String,
    val masks: List<MaskedEmail>,
)

data class MaskHygieneSummary(
    val pendingCount: Int = 0,
    val unlabeledCount: Int = 0,
    val duplicateDomainCount: Int = 0,
    val duplicateMaskCount: Int = 0,
    val dormantCount: Int = 0,
    val totalFlaggedCount: Int = pendingCount + unlabeledCount + duplicateMaskCount + dormantCount,
) {
    val hasFindings: Boolean
        get() = totalFlaggedCount > 0 ||
            pendingCount > 0 ||
            unlabeledCount > 0 ||
            duplicateDomainCount > 0 ||
            dormantCount > 0

    fun countOf(bucket: MaskHygieneBucket): Int = when (bucket) {
        MaskHygieneBucket.PENDING -> pendingCount
        MaskHygieneBucket.UNLABELED -> unlabeledCount
        MaskHygieneBucket.DUPLICATE_DOMAINS -> duplicateMaskCount
        MaskHygieneBucket.DORMANT -> dormantCount
    }

    fun firstNonEmptyBucket(): MaskHygieneBucket? =
        MaskHygieneBucket.entries.firstOrNull { countOf(it) > 0 }

    companion object {
        val EMPTY: MaskHygieneSummary = MaskHygieneSummary()
    }
}

data class MaskHygieneReport(
    val pending: List<MaskedEmail> = emptyList(),
    val unlabeled: List<MaskedEmail> = emptyList(),
    val duplicateDomains: List<DuplicateDomainGroup> = emptyList(),
    val dormant: List<MaskedEmail> = emptyList(),
) {
    val summary: MaskHygieneSummary = MaskHygieneSummary(
        pendingCount = pending.size,
        unlabeledCount = unlabeled.size,
        duplicateDomainCount = duplicateDomains.size,
        duplicateMaskCount = duplicateDomains.sumOf { it.masks.size },
        dormantCount = dormant.size,
        totalFlaggedCount = buildSet {
            pending.forEach { add(it.id) }
            unlabeled.forEach { add(it.id) }
            duplicateDomains.forEach { group -> group.masks.forEach { add(it.id) } }
            dormant.forEach { add(it.id) }
        }.size,
    )

    val hasFindings: Boolean
        get() = summary.hasFindings

    fun countOf(bucket: MaskHygieneBucket): Int = when (bucket) {
        MaskHygieneBucket.PENDING -> summary.pendingCount
        MaskHygieneBucket.UNLABELED -> summary.unlabeledCount
        MaskHygieneBucket.DUPLICATE_DOMAINS -> summary.duplicateMaskCount
        MaskHygieneBucket.DORMANT -> summary.dormantCount
    }

    fun masksIn(bucket: MaskHygieneBucket): List<MaskedEmail> = when (bucket) {
        MaskHygieneBucket.PENDING -> pending
        MaskHygieneBucket.UNLABELED -> unlabeled
        MaskHygieneBucket.DUPLICATE_DOMAINS -> duplicateDomains.flatMap { it.masks }
        MaskHygieneBucket.DORMANT -> dormant
    }

    fun firstNonEmptyBucket(): MaskHygieneBucket? =
        MaskHygieneBucket.entries.firstOrNull { countOf(it) > 0 }

    companion object {
        val EMPTY: MaskHygieneReport = MaskHygieneReport()
    }
}

/**
 * Pure-Kotlin on-device analyzer that derives hygiene cleanup buckets from cached masks.
 *
 * Accepts an explicit [now] timestamp so classification is deterministic and testable.
 */
object MaskHygieneAnalyzer {

    const val DORMANT_THRESHOLD_DAYS: Long = 180L
    private const val SECONDS_PER_DAY: Long = 86_400L

    private val pendingComparator: Comparator<MaskedEmail> =
        compareBy<MaskedEmail, Instant?>(nullsLast()) { it.createdAt }
            .thenBy { it.id }

    private val unlabeledComparator: Comparator<MaskedEmail> =
        compareByDescending<MaskedEmail, Instant?>(nullsFirst()) { it.createdAt }
            .thenBy { it.id }

    private val dormantComparator: Comparator<MaskedEmail> =
        compareBy<MaskedEmail, Instant?>(nullsLast()) { it.lastActivityAt }
            .thenBy { it.id }

    private val duplicateGroupComparator: Comparator<DuplicateDomainGroup> =
        compareByDescending<DuplicateDomainGroup> { it.masks.size }
            .thenBy { it.host }

    private val DUPLICATE_HOST_SENTINEL: Any = Any()

    /**
     * Lightweight single-pass summary for closed-sheet consumers (such as the list hygiene banner).
     * Produces the exact same counts as [analyze]`.summary` without allocating or sorting bucket
     * lists or [DuplicateDomainGroup] entries.
     */
    fun summarize(emails: List<MaskedEmail>, now: Instant): MaskHygieneSummary {
        if (emails.isEmpty()) return MaskHygieneSummary.EMPTY

        val dormantCutoff = now.minusSeconds(DORMANT_THRESHOLD_DAYS * SECONDS_PER_DAY)
        var pendingCount = 0
        var unlabeledCount = 0
        var duplicateDomainCount = 0
        var duplicateMaskCount = 0
        var dormantCount = 0
        val flaggedIds = HashSet<String>()
        val hostState = HashMap<String, Any>()

        for (email in emails) {
            if (email.state == EmailState.DELETED) continue

            var flagged = false
            if (email.state == EmailState.PENDING) {
                pendingCount++
                flagged = true
            }

            if (email.forDomain.isNullOrBlank() && email.description.isNullOrBlank()) {
                unlabeledCount++
                flagged = true
            }

            if (email.state == EmailState.ENABLED) {
                val lastActivity = email.lastActivityAt
                if (lastActivity != null && lastActivity.isBefore(dormantCutoff)) {
                    dormantCount++
                    flagged = true
                }
            }

            if (flagged) {
                flaggedIds.add(email.id)
            }

            val host = ShareMaskResolver.canonicalHost(email.forDomain)
            if (host != null) {
                when (val existing = hostState[host]) {
                    null -> hostState[host] = email.id
                    is String -> {
                        duplicateDomainCount++
                        duplicateMaskCount += 2
                        flaggedIds.add(existing)
                        flaggedIds.add(email.id)
                        hostState[host] = DUPLICATE_HOST_SENTINEL
                    }
                    else -> {
                        duplicateMaskCount++
                        flaggedIds.add(email.id)
                    }
                }
            }
        }

        return MaskHygieneSummary(
            pendingCount = pendingCount,
            unlabeledCount = unlabeledCount,
            duplicateDomainCount = duplicateDomainCount,
            duplicateMaskCount = duplicateMaskCount,
            dormantCount = dormantCount,
            totalFlaggedCount = flaggedIds.size,
        )
    }

    fun analyze(emails: List<MaskedEmail>, now: Instant): MaskHygieneReport {
        if (emails.isEmpty()) return MaskHygieneReport.EMPTY

        val dormantCutoff = now.minusSeconds(DORMANT_THRESHOLD_DAYS * SECONDS_PER_DAY)
        val pending = mutableListOf<MaskedEmail>()
        val unlabeled = mutableListOf<MaskedEmail>()
        val dormant = mutableListOf<MaskedEmail>()
        val nonDeleted = ArrayList<MaskedEmail>(emails.size)

        for (email in emails) {
            if (email.state == EmailState.DELETED) continue
            nonDeleted.add(email)

            if (email.state == EmailState.PENDING) {
                pending.add(email)
            }

            if (email.forDomain.isNullOrBlank() && email.description.isNullOrBlank()) {
                unlabeled.add(email)
            }

            if (email.state == EmailState.ENABLED) {
                val lastActivity = email.lastActivityAt
                if (lastActivity != null && lastActivity.isBefore(dormantCutoff)) {
                    dormant.add(email)
                }
            }
        }

        pending.sortWith(pendingComparator)
        unlabeled.sortWith(unlabeledComparator)
        dormant.sortWith(dormantComparator)

        val duplicateDomains = ShareMaskResolver.indexMasksByHost(nonDeleted)
            .asSequence()
            .filter { (_, masks) -> masks.size >= 2 }
            .map { (host, masks) -> DuplicateDomainGroup(host = host, masks = masks) }
            .sortedWith(duplicateGroupComparator)
            .toList()

        return MaskHygieneReport(
            pending = pending,
            unlabeled = unlabeled,
            duplicateDomains = duplicateDomains,
            dormant = dormant,
        )
    }

    /**
     * Returns the earliest epoch-millisecond timestamp strictly after [now] when any
     * currently non-dormant `ENABLED` mask in [emails] crosses the dormancy cutoff,
     * or `null` if no future dormancy transition is pending.
     */
    fun nextDormancyDeadlineMillis(emails: List<MaskedEmail>, now: Instant): Long? {
        if (emails.isEmpty()) return null
        val thresholdSeconds = DORMANT_THRESHOLD_DAYS * SECONDS_PER_DAY
        val dormantCutoff = now.minusSeconds(thresholdSeconds)
        var earliestDeadlineMs: Long? = null
        for (email in emails) {
            if (email.state != EmailState.ENABLED) continue
            val lastActivity = email.lastActivityAt ?: continue
            if (lastActivity.isBefore(dormantCutoff)) continue
            val boundaryMillis = runCatching {
                lastActivity.plusSeconds(thresholdSeconds).toEpochMilli()
            }.getOrNull() ?: continue
            if (boundaryMillis == Long.MAX_VALUE) continue
            val deadlineMs = boundaryMillis + 1L
            if (earliestDeadlineMs == null || deadlineMs < earliestDeadlineMs) {
                earliestDeadlineMs = deadlineMs
            }
        }
        return earliestDeadlineMs
    }
}
