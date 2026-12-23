package com.fastmask.domain.model

import java.time.Instant
import java.util.Locale

enum class MaskSortDirectionGroup {
    DATE,
    TEXT,
    STATUS,
}

enum class SortDirection {
    DESCENDING,
    ASCENDING;

    companion object {
        val DEFAULT = DESCENDING

        fun fromNameOrNull(name: String?): SortDirection? =
            entries.firstOrNull { it.name == name }
    }
}

enum class MaskSortField(
    val directionGroup: MaskSortDirectionGroup,
    val defaultDirection: SortDirection,
) {
    LAST_ACTIVITY(MaskSortDirectionGroup.DATE, SortDirection.DESCENDING),
    LAST_MESSAGE(MaskSortDirectionGroup.DATE, SortDirection.DESCENDING),
    CREATED_AT(MaskSortDirectionGroup.DATE, SortDirection.DESCENDING),
    SITE_DOMAIN(MaskSortDirectionGroup.TEXT, SortDirection.ASCENDING),
    EMAIL_ADDRESS(MaskSortDirectionGroup.TEXT, SortDirection.ASCENDING),
    STATUS(MaskSortDirectionGroup.STATUS, SortDirection.ASCENDING);

    companion object {
        val DEFAULT = LAST_ACTIVITY

        fun fromNameOrNull(name: String?): MaskSortField? =
            entries.firstOrNull { it.name == name }
    }
}

data class MaskSort(
    val field: MaskSortField = MaskSortField.DEFAULT,
    val direction: SortDirection = MaskSortField.DEFAULT.defaultDirection,
) {
    val isDefault: Boolean
        get() = this == DEFAULT

    fun withField(newField: MaskSortField): MaskSort {
        val nextDirection = if (field.directionGroup == newField.directionGroup) {
            direction
        } else {
            newField.defaultDirection
        }
        return MaskSort(field = newField, direction = nextDirection)
    }

    fun comparator(): Comparator<MaskedEmail> = Comparator { a, b ->
        val primary = when (field) {
            MaskSortField.LAST_ACTIVITY -> compareNullableInstants(a.lastActivityAt, b.lastActivityAt, direction)
            MaskSortField.LAST_MESSAGE -> compareNullableInstants(a.lastMessageAt, b.lastMessageAt, direction)
            MaskSortField.CREATED_AT -> compareNullableInstants(a.createdAt, b.createdAt, direction)
            MaskSortField.SITE_DOMAIN -> compareSiteHosts(a.siteHost, b.siteHost, direction)
            MaskSortField.EMAIL_ADDRESS -> compareCaseInsensitive(a.email, b.email, direction)
            MaskSortField.STATUS -> compareStatus(a.state, b.state, direction)
        }
        if (primary != 0) return@Comparator primary

        val byEmail = compareIgnoreCaseRoot(a.email, b.email)
        if (byEmail != 0) return@Comparator byEmail

        a.id.compareTo(b.id)
    }

    companion object {
        val DEFAULT = MaskSort()

        /**
         * Safely restores a persisted sort preference. If either stored value is missing or
         * unrecognized (for example after corruption or an older/future schema), falls back to
         * Last activity descending.
         */
        fun fromStored(fieldName: String?, directionName: String?): MaskSort {
            val field = MaskSortField.fromNameOrNull(fieldName) ?: return DEFAULT
            val direction = SortDirection.fromNameOrNull(directionName) ?: return DEFAULT
            return MaskSort(field = field, direction = direction)
        }

        fun statusRank(state: EmailState): Int = when (state) {
            EmailState.ENABLED -> 0
            EmailState.PENDING -> 1
            EmailState.DISABLED -> 2
            EmailState.DELETED -> 3
        }
    }
}

private fun compareNullableInstants(a: Instant?, b: Instant?, direction: SortDirection): Int =
    when (direction) {
        // Newest first; null (e.g. never used) placed last.
        SortDirection.DESCENDING -> compareValues(b, a)
        // Oldest first; null (e.g. never used) placed first.
        SortDirection.ASCENDING -> compareValues(a, b)
    }

private fun compareSiteHosts(a: String?, b: String?, direction: SortDirection): Int {
    val hostA = a?.takeIf { it.isNotBlank() }
    val hostB = b?.takeIf { it.isNotBlank() }
    return when {
        hostA == null && hostB == null -> 0
        // Blank or missing domains always sort last.
        hostA == null -> 1
        hostB == null -> -1
        direction == SortDirection.ASCENDING -> compareIgnoreCaseRoot(hostA, hostB)
        else -> compareIgnoreCaseRoot(hostB, hostA)
    }
}

private fun compareCaseInsensitive(a: String, b: String, direction: SortDirection): Int =
    when (direction) {
        SortDirection.ASCENDING -> compareIgnoreCaseRoot(a, b)
        SortDirection.DESCENDING -> compareIgnoreCaseRoot(b, a)
    }

internal fun compareIgnoreCaseRoot(a: String, b: String): Int {
    if (a === b) return 0
    val lenA = a.length
    val lenB = b.length
    val minLen = minOf(lenA, lenB)
    for (i in 0 until minLen) {
        val ca = a[i]
        val cb = b[i]
        if (ca.code >= 0x80 || cb.code >= 0x80) {
            return a.lowercase(Locale.ROOT).compareTo(b.lowercase(Locale.ROOT))
        }
        if (ca == cb) continue
        val la = if (ca in 'A'..'Z') ca.code + 32 else ca.code
        val lb = if (cb in 'A'..'Z') cb.code + 32 else cb.code
        if (la != lb) return la - lb
    }
    return lenA - lenB
}

private fun compareStatus(a: EmailState, b: EmailState, direction: SortDirection): Int {
    val rankA = MaskSort.statusRank(a)
    val rankB = MaskSort.statusRank(b)
    return when (direction) {
        // Active -> Pending -> Off -> Archived
        SortDirection.ASCENDING -> rankA.compareTo(rankB)
        // Archived -> Off -> Pending -> Active
        SortDirection.DESCENDING -> rankB.compareTo(rankA)
    }
}
