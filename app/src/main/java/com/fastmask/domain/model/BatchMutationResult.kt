package com.fastmask.domain.model

/**
 * Outcome of a batched mask mutation across one or more JMAP `MaskedEmail/set` calls.
 */
data class BatchMutationResult(
    val succeededIds: Set<String>,
    val failedIds: Set<String>,
    val unknownIds: Set<String> = emptySet(),
) {
    val hasSuccesses: Boolean get() = succeededIds.isNotEmpty()
    val hasFailures: Boolean get() = failedIds.isNotEmpty()
    val hasUnknowns: Boolean get() = unknownIds.isNotEmpty()
}
