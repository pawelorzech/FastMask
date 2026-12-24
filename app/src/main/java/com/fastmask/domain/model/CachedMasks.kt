package com.fastmask.domain.model

import java.time.Instant

/**
 * Anything showing cached masks has to tell the user how old they are.
 *
 * [cachedAt] is when the snapshot was last validated against the server (shown in
 * offline banners and the widget "Updated X ago" label). [contentUpdatedAt] is when
 * the mask list itself was last written from a full fetch or changed delta.
 */
data class CachedMasks(
    val masks: List<MaskedEmail>,
    val cachedAt: Instant,
    val contentUpdatedAt: Instant = cachedAt,
)
